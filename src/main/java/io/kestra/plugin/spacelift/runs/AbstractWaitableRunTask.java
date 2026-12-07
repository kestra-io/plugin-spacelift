package io.kestra.plugin.spacelift.runs;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.RunnableTaskException;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.kestra.plugin.spacelift.SpaceliftClient;
import io.kestra.plugin.spacelift.SpaceliftTransientException;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.slf4j.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractWaitableRunTask extends AbstractStackTask implements RunnableTask<RunOutcome> {
    static final String DISCARD_MUTATION = "mutation RunDiscard($stack: ID!, $run: ID, $note: String) { runDiscard(stack: $stack, run: $run, note: $note) { id state } }";
    private static final String STATE_QUERY = "query RunState($stack: ID!, $run: ID!) { stack(id: $stack) { autodeploy run(id: $run) { id state finished } } }";
    private static final String CANCEL_MUTATION = "mutation RunCancel($stack: ID!, $run: ID!, $note: String) { runCancel(stack: $stack, run: $run, note: $note) { id } }";
    private static final String STOP_MUTATION = "mutation RunStop($stack: ID!, $run: ID!, $note: String) { runStop(stack: $stack, run: $run, note: $note) { id } }";
    private static final int MAX_CONSECUTIVE_FAILURES = 5;
    private static final Duration MIN_POLL_FREQUENCY = Duration.ofSeconds(1);
    private static final Duration KILL_TIMEOUT = Duration.ofSeconds(5);

    @Schema(
        title = "Wait for the run",
        description = "Whether to wait until the run reaches a final state or `UNCONFIRMED`. Defaults to `false`, which returns as soon as the run is created."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Boolean> wait = Property.ofValue(false);

    @Schema(title = "Poll frequency", description = "Delay between two reads of the run state while waiting. Defaults to 5 seconds, the minimum is 1 second.")
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> pollFrequency = Property.ofValue(Duration.ofSeconds(5));

    @Schema(
        title = "Maximum wait duration",
        description = """
            How long to wait for the run before failing the task. Defaults to 1 hour. \
            The run is not cancelled when this is exceeded and keeps running in Spacelift. \
            To also cancel the run, use the task `timeout` instead."""
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> maxDuration = Property.ofValue(Duration.ofHours(1));

    @Schema(
        title = "Fetch the logs",
        description = """
            Whether to store the logs of the run in internal storage once the wait is over, including for a failed run. \
            Only used when `wait` is `true`. Defaults to `true`. A failure to fetch the logs does not fail the task."""
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Boolean> fetchLogs = Property.ofValue(true);

    @Getter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private final AtomicReference<Runnable> killable = new AtomicReference<>();

    @Getter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private final AtomicReference<String> lastState = new AtomicReference<>();

    @Getter(AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private final AtomicBoolean isKilled = new AtomicBoolean(false);

    protected record WaitSettings(boolean isWaiting, Duration pollFrequency, Duration maxDuration, boolean shouldFetchLogs) {
    }

    protected WaitSettings renderWaitSettings(RunContext runContext) throws Exception {
        var rPollFrequency = runContext.render(pollFrequency).as(Duration.class).orElse(Duration.ofSeconds(5));
        if (rPollFrequency.compareTo(MIN_POLL_FREQUENCY) < 0) {
            throw new IllegalArgumentException("pollFrequency must be at least 1 second to stay within the Spacelift rate limits, got %s".formatted(rPollFrequency));
        }
        return new WaitSettings(
            runContext.render(wait).as(Boolean.class).orElse(false),
            rPollFrequency,
            runContext.render(maxDuration).as(Duration.class).orElse(Duration.ofHours(1)),
            runContext.render(fetchLogs).as(Boolean.class).orElse(true)
        );
    }

    protected boolean hasBeenKilled() {
        return isKilled.get();
    }

    protected RunOutcome followRun(RunContext runContext, SpaceliftClient client, String rStackId, String runId, WaitSettings settings) throws Exception {
        killable.set(() -> cancelRun(runContext, rStackId, runId));
        if (isKilled.get()) {
            startCancel();
        }
        if (!settings.isWaiting()) {
            return RunOutcome.builder().runId(runId).build();
        }

        var logger = runContext.logger();
        var runUrl = client.runUrl(rStackId, runId);
        var state = waitForRun(client, rStackId, runId, settings.pollFrequency(), settings.maxDuration(), runUrl, logger);
        // The wait is over, so a kill during the log fetch must not cancel a run the task already reached.
        killable.set(null);
        var taskState = RunState.taskState(state);
        if (taskState.isEmpty()) {
            logger.info("Stopped waiting for run {}, its state is {}.", runId, state);
        } else if (taskState.get() == State.Type.FAILED) {
            logger.error("Run {} ended in state {}. View it in Spacelift: {}", runId, state, runUrl);
        } else {
            logger.warn("Run {} ended in state {}. View it in Spacelift: {}", runId, state, runUrl);
        }
        var logsUri = settings.shouldFetchLogs() && !isKilled.get() ? RunLogs.fetchOrWarn(runContext, client, rStackId, runId) : null;
        return RunOutcome.builder().runId(runId).state(state).logsUri(logsUri).build();
    }

    private String waitForRun(SpaceliftClient client, String rStackId, String runId, Duration pollFrequency, Duration maxDuration, String runUrl, Logger logger) throws Exception {
        var deadline = Instant.now().plus(maxDuration);
        var failures = 0;
        while (!isKilled.get()) {
            JsonNode stack;
            try {
                stack = client.query(STATE_QUERY, Map.of("stack", rStackId, "run", runId)).path("stack");
                failures = 0;
            } catch (SpaceliftTransientException e) {
                if (++failures > MAX_CONSECUTIVE_FAILURES) {
                    throw e;
                }
                logger.warn("Could not read the state of run {} (attempt {} of {}), retrying: {}", runId, failures, MAX_CONSECUTIVE_FAILURES, e.getMessage());
                failIfPastDeadline(deadline, runId, maxDuration, runUrl);
                Thread.sleep(pollFrequency);
                continue;
            }

            var run = stack.path("run");
            if (run.isMissingNode() || run.isNull()) {
                throw new IllegalStateException("Run '%s' was not found on stack '%s', check that it was not deleted".formatted(runId, rStackId));
            }

            var state = run.path("state").asText(null);
            if (!Objects.equals(state, lastState.getAndSet(state))) {
                logger.info("Run {} is now {}.", runId, state);
            }

            var isUnconfirmed = RunState.UNCONFIRMED.name().equals(state);
            if (run.path("finished").asBoolean(false) || (isUnconfirmed && !stack.path("autodeploy").asBoolean(false))) {
                return state;
            }
            failIfPastDeadline(deadline, runId, maxDuration, runUrl);
            Thread.sleep(pollFrequency);
        }
        return lastState.get();
    }

    // The outputs go with the failure so that a flow can still read the run ID.
    private void failIfPastDeadline(Instant deadline, String runId, Duration maxDuration, String runUrl) throws RunnableTaskException {
        if (Instant.now().isAfter(deadline)) {
            var state = lastState.get();
            throw new RunnableTaskException(
                "Run %s is still %s after %s. It keeps running in Spacelift: %s".formatted(runId, state == null ? "unknown" : state, maxDuration, runUrl),
                RunOutcome.builder().runId(runId).state(state).build()
            );
        }
    }

    // Cancel for a run that has not started, discard for one waiting to be applied, stop for one in progress.
    private static List<String> cancelMutations(String state) {
        if (state == null) {
            return List.of(CANCEL_MUTATION, DISCARD_MUTATION, STOP_MUTATION);
        }
        var runState = RunState.of(state).orElse(RunState.UNKNOWN);
        if (runState.isFinal()) {
            return List.of();
        }
        if (runState == RunState.UNCONFIRMED) {
            return List.of(DISCARD_MUTATION, CANCEL_MUTATION, STOP_MUTATION);
        }
        return runState.isDiscardable() ? List.of(CANCEL_MUTATION, DISCARD_MUTATION, STOP_MUTATION) : List.of(STOP_MUTATION, DISCARD_MUTATION, CANCEL_MUTATION);
    }

    // The mutation matching the last polled state goes first, the others cover a state that changed since.
    private void cancelRun(RunContext runContext, String stackId, String runId) {
        var logger = runContext.logger();
        var variables = Map.<String, Object>of("stack", stackId, "run", runId, "note", "Stopped by Kestra");
        var mutations = cancelMutations(lastState.get());
        if (mutations.isEmpty()) {
            return;
        }

        try (var client = SpaceliftClient.of(runContext, this, KILL_TIMEOUT, KILL_TIMEOUT)) {
            Exception lastFailure = null;
            for (var mutation : mutations) {
                try {
                    client.query(mutation, variables);
                    logger.info("Cancelled run {} on stack {}.", runId, stackId);
                    return;
                } catch (Exception e) {
                    lastFailure = e;
                }
            }
            logger.warn("Could not cancel run {} on stack {}. Cancel it manually in Spacelift. Reason: {}", runId, stackId, lastFailure.getMessage());
        } catch (Exception e) {
            logger.warn("Could not cancel run {} on stack {}. Cancel it manually in Spacelift. Reason: {}", runId, stackId, e.getMessage());
        }
    }

    @Override
    public void kill() {
        if (isKilled.compareAndSet(false, true)) {
            startCancel();
        }
    }

    // Hands the cancel over once, whether kill() or the run reaches it first.
    private void startCancel() {
        // On a task timeout kill() runs on the run thread, so the cancel gets its own thread to keep kill() from blocking.
        Optional.ofNullable(killable.getAndSet(null)).ifPresent(cancel -> Thread.ofVirtual().name("spacelift-run-cancel").start(cancel));
    }
}
