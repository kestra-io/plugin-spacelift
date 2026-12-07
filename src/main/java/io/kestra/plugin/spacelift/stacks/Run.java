package io.kestra.plugin.spacelift.stacks;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.SpaceliftClient;
import io.kestra.plugin.spacelift.SpaceliftTransientException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.slf4j.Logger;

import java.time.Duration;
import java.util.HashMap;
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
@Schema(
    title = "Run a Spacelift stack",
    description = """
        Starts a tracked run, which can deploy, or a proposed run, which only previews the changes. \
        With `wait` set to `true`, the task waits until the run reaches a final state or `UNCONFIRMED`, \
        which is when a run needs a decision. A stack with autodeploy confirms by itself, so the wait goes on to the final state.

        The task state follows the run: a `FAILED` run fails the task, a `CANCELED`, `DISCARDED` or `STOPPED` run ends it as a warning, \
        and every other state is a success. The outputs `runId` and `state` are returned in all cases, so a failure branch can still use them. \
        If the execution is killed, the run is cancelled, discarded or stopped, depending on its state."""
)
@Plugin(
    examples = {
        @Example(
            title = "Deploy a stack and wait for the result",
            full = true,
            code = """
                id: spacelift_run_stack
                namespace: company.team

                tasks:
                  - id: deploy
                    type: io.kestra.plugin.spacelift.stacks.Run
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    wait: true

                  - id: log_result
                    type: io.kestra.plugin.core.log.Log
                    message: "Run {{ outputs.deploy.runId }} ended in state {{ outputs.deploy.state }}"
                """
        ),
        @Example(
            title = "Preview the changes of a commit with a proposed run",
            full = true,
            code = """
                id: spacelift_preview_stack
                namespace: company.team

                tasks:
                  - id: preview
                    type: io.kestra.plugin.spacelift.stacks.Run
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    runType: PROPOSED
                    commitSha: 4f2a9c1d7e3b5a60812c4d9e0f1a2b3c4d5e6f70
                    wait: true
                """
        )
    }
)
public class Run extends AbstractStackTask implements RunnableTask<Run.Output> {
    private static final String TRIGGER_MUTATION = "mutation RunTrigger($stack: ID!, $sha: String, $type: RunType) { runTrigger(stack: $stack, commitSha: $sha, runType: $type) { id } }";
    private static final String STATE_QUERY = "query RunState($stack: ID!, $run: ID!) { stack(id: $stack) { autodeploy run(id: $run) { id state finished } } }";
    private static final String CANCEL_MUTATION = "mutation RunCancel($stack: ID!, $run: ID!, $note: String) { runCancel(stack: $stack, run: $run, note: $note) { id } }";
    private static final String DISCARD_MUTATION = "mutation RunDiscard($stack: ID!, $run: ID, $note: String) { runDiscard(stack: $stack, run: $run, note: $note) { id } }";
    private static final String STOP_MUTATION = "mutation RunStop($stack: ID!, $run: ID!, $note: String) { runStop(stack: $stack, run: $run, note: $note) { id } }";
    private static final int MAX_CONSECUTIVE_FAILURES = 5;
    private static final Duration MIN_POLL_INTERVAL = Duration.ofSeconds(1);
    private static final Duration KILL_TIMEOUT = Duration.ofSeconds(5);

    @Schema(
        title = "Run type",
        description = "`TRACKED` runs can deploy, `PROPOSED` runs only preview the changes. Defaults to `TRACKED`."
    )
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<RunType> runType = Property.ofValue(RunType.TRACKED);

    @Schema(title = "Commit SHA", description = "Commit to run. Defaults to the head of the tracked branch.")
    @PluginProperty(group = "source")
    private Property<String> commitSha;

    @Schema(
        title = "Wait for the run",
        description = "Whether to wait until the run reaches a final state or `UNCONFIRMED`. Defaults to `false`, which returns as soon as the run is created."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Boolean> wait = Property.ofValue(false);

    @Schema(title = "Poll interval", description = "Delay between two reads of the run state while waiting. Defaults to 5 seconds, the minimum is 1 second.")
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Duration> pollInterval = Property.ofValue(Duration.ofSeconds(5));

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

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunType = runContext.render(runType).as(RunType.class).orElse(RunType.TRACKED);
        var rCommitSha = runContext.render(commitSha).as(String.class).orElse(null);
        var rWait = runContext.render(wait).as(Boolean.class).orElse(false);
        var rPollInterval = runContext.render(pollInterval).as(Duration.class).orElse(Duration.ofSeconds(5));
        var logger = runContext.logger();
        if (rPollInterval.compareTo(MIN_POLL_INTERVAL) < 0) {
            throw new IllegalArgumentException("pollInterval must be at least 1 second to stay within the Spacelift rate limits, got %s".formatted(rPollInterval));
        }

        try (var client = client(runContext)) {
            var variables = new HashMap<String, Object>();
            variables.put("stack", rStackId);
            variables.put("type", rRunType.name());
            if (rCommitSha != null) {
                variables.put("sha", rCommitSha);
            }

            var runId = client.query(TRIGGER_MUTATION, variables).path("runTrigger").path("id").asText(null);
            if (runId == null) {
                throw new IllegalStateException("Spacelift did not return a run ID for stack '%s', check the stack in Spacelift before retrying".formatted(rStackId));
            }
            killable.set(() -> cancelRun(runContext, rStackId, runId));
            if (isKilled.get()) {
                startCancel();
            }
            logger.info("Started a {} run {} on stack {}. View it in Spacelift: {}", rRunType, runId, rStackId, AbstractStackTask.url(runContext, endpoint, "%s/run/%s".formatted(rStackId, runId)));

            if (!rWait) {
                return Output.builder().runId(runId).build();
            }

            var state = waitForRun(runContext, client, rStackId, runId, rPollInterval, logger);
            logger.info("Stopped waiting for run {}, its state is {}.", runId, state);
            return Output.builder().runId(runId).state(state).build();
        }
    }

    private String waitForRun(RunContext runContext, SpaceliftClient client, String rStackId, String runId, Duration pollInterval, Logger logger) throws Exception {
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
                Thread.sleep(pollInterval);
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
            Thread.sleep(pollInterval);
        }
        return lastState.get();
    }

    // Cancel for a run that has not started, discard for one waiting to be applied, stop for one in progress.
    private static List<String> cancelMutations(String state) {
        if (state == null) {
            return List.of(CANCEL_MUTATION, DISCARD_MUTATION, STOP_MUTATION);
        }
        return switch (state) {
            case "FINISHED", "FAILED", "CANCELED", "DISCARDED", "STOPPED", "SKIPPED" -> List.of();
            case "QUEUED", "PENDING", "PENDING_REVIEW", "READY" -> List.of(CANCEL_MUTATION, DISCARD_MUTATION, STOP_MUTATION);
            case "UNCONFIRMED" -> List.of(DISCARD_MUTATION, CANCEL_MUTATION, STOP_MUTATION);
            default -> List.of(STOP_MUTATION, DISCARD_MUTATION, CANCEL_MUTATION);
        };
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

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Run ID", description = "ID of the Spacelift run.")
        private final String runId;

        @Schema(
            title = "Run state",
            description = "State of the run when the task stopped waiting. Absent when `wait` is `false`."
        )
        private final String state;

        @Override
        public Optional<State.Type> finalState() {
            return RunState.taskState(state);
        }
    }
}
