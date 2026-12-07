package io.kestra.plugin.spacelift.stacks;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerOutput;
import io.kestra.core.models.triggers.TriggerService;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.kestra.plugin.spacelift.SpaceliftClient;
import io.kestra.plugin.spacelift.SpaceliftConnectionInterface;
import io.kestra.plugin.spacelift.runs.RunLogs;
import io.kestra.plugin.spacelift.runs.RunState;
import io.kestra.plugin.spacelift.runs.RunType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Trigger a flow when a Spacelift run reaches a state",
    description = """
        Polls the most recent runs of a stack and starts one execution per run that is in one of the configured `states`. \
        By default these are the final states, so the trigger fires once per finished run. \
        List `UNCONFIRMED` in `states` to also fire when a run waits for a decision. \
        A run fires once per configured state, so a run that reaches `UNCONFIRMED` and later `FAILED` fires twice when both are listed. \
        The first poll fires nothing and only records the runs already in a configured state, so that old runs do not flood the flow. \
        If several runs match, one execution starts per poll, oldest first. \
        A run that leaves the page of recent runs before its turn does not fire. \
        The delivered runs are kept in the namespace KV store.

        Authenticate with `apiKeySecret`. `oidcToken()` needs a running execution, so it is not available to a trigger."""
)
@Plugin(
    examples = {
        @Example(
            title = "Notify when a production run fails or needs confirmation",
            full = true,
            code = """
                id: spacelift_run_alert
                namespace: company.team

                triggers:
                  - id: on_run_state
                    type: io.kestra.plugin.spacelift.stacks.Trigger
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    states:
                      - FAILED
                      - UNCONFIRMED
                    interval: PT2M

                tasks:
                  - id: notify
                    type: io.kestra.plugin.core.log.Log
                    message: "Run {{ trigger.runId }} on {{ trigger.stackId }} is {{ trigger.state }}, logs: {{ trigger.logsUri }}"
                """
        )
    }
)
public class Trigger extends AbstractTrigger implements PollingTriggerInterface, TriggerOutput<Trigger.Output>, SpaceliftConnectionInterface {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final String RUNS_QUERY = """
        query StackRuns($stack: ID!) {
          stack(id: $stack) {
            %s { id state finished title branch commit { hash } triggeredBy }
          }
        }""";

    @Schema(title = ENDPOINT_TITLE, description = ENDPOINT_DESCRIPTION)
    @NotNull
    @PluginProperty(group = "connection")
    private Property<String> endpoint;

    @Schema(title = API_KEY_ID_TITLE, description = "ID of the Spacelift API key.")
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    private Property<String> apiKeyId;

    @Schema(title = API_KEY_SECRET_TITLE, description = "Secret of the Spacelift API key, exchanged for a short-lived session token on every poll.")
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    private Property<String> apiKeySecret;

    @Schema(title = "Stack ID", description = "ID (slug) of the stack to watch, as shown in the stack URL.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> stackId;

    @Schema(title = "Run type", description = "Which runs to watch, `TRACKED` or `PROPOSED`. Defaults to `TRACKED`.")
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<RunType> runType = Property.ofValue(RunType.TRACKED);

    @Schema(
        title = "Run states",
        description = """
            States that fire the trigger. Defaults to every final state, as reported by Spacelift. \
            `UNCONFIRMED` fires only when listed here."""
    )
    @PluginProperty(group = "processing")
    private Property<List<RunState>> states;

    @Schema(
        title = "Fetch the logs",
        description = """
            Whether to store the logs of the run that fired the trigger in internal storage and return their URI as `logsUri`. \
            Defaults to `true`. A failure to fetch the logs does not stop the execution."""
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Boolean> fetchLogs = Property.ofValue(true);

    @Schema(title = "Polling interval", description = "How often to look at the runs. Defaults to 5 minutes.")
    @Builder.Default
    @PluginProperty(group = "execution")
    private Duration interval = Duration.ofMinutes(5);

    @Override
    public Optional<Execution> evaluate(ConditionContext conditionContext, TriggerContext context) throws Exception {
        try (var client = client(conditionContext.getRunContext())) {
            return evaluate(client, conditionContext, context);
        }
    }

    private Optional<Execution> evaluate(SpaceliftClient client, ConditionContext conditionContext, TriggerContext context) throws Exception {
        var runContext = conditionContext.getRunContext();
        var rStackId = AbstractStackTask.renderStackId(runContext, stackId);
        var rRunType = runContext.render(runType).as(RunType.class).orElse(RunType.TRACKED);
        var rStates = runContext.render(states).asList(RunState.class);
        var rFetchLogs = runContext.render(fetchLogs).as(Boolean.class).orElse(true);

        var field = rRunType == RunType.PROPOSED ? "proposedRuns" : "runs";
        var nodes = client.query(RUNS_QUERY.formatted(field), Map.of("stack", rStackId)).path("stack");
        if (nodes.isMissingNode() || nodes.isNull()) {
            throw AbstractStackTask.notFound(rStackId);
        }
        var runs = new ArrayList<RunNode>();
        nodes.path(field).forEach(node -> runs.add(MAPPER.convertValue(node, RunNode.class)));

        var kv = runContext.namespaceKv(context.getNamespace());
        var key = watermarkKey(context.getFlowId(), getId(), rStackId, rRunType, rStates);
        var delivered = readDelivered(kv, key);

        var pageIds = runs.stream().map(RunNode::id).collect(Collectors.toSet());
        var matching = runs.stream()
            .filter(run -> rStates.isEmpty() ? run.finished() : RunState.of(run.state()).filter(rStates::contains).isPresent())
            .toList();

        if (delivered == null) {
            runContext.logger().info("First check of stack {}: recorded {} existing runs as already seen, so they will not start an execution.", rStackId, matching.size());
            persistDelivered(kv, key, matching.stream().map(Trigger::entry).collect(Collectors.toSet()));
            return Optional.empty();
        }

        // A run that left the page of recent runs can no longer fire, so its entries are dropped.
        delivered.removeIf(entry -> !pageIds.contains(entry.substring(0, entry.indexOf(':'))));

        // Runs come newest first, the oldest undelivered one fires first.
        var pending = new ArrayList<>(matching.stream().filter(run -> !delivered.contains(entry(run))).toList());
        Collections.reverse(pending);

        if (pending.isEmpty()) {
            persistDelivered(kv, key, delivered);
            return Optional.empty();
        }

        var target = pending.getFirst();
        if (pending.size() > 1) {
            runContext.logger().warn("{} more runs on stack {} are waiting and will start one per poll. Lower interval if this backlog keeps growing.", pending.size() - 1, rStackId);
        }
        delivered.add(entry(target));
        persistDelivered(kv, key, delivered);

        runContext.logger().info("Run {} on stack {} reached state {}, starting an execution.", target.id(), rStackId, target.state());
        URI logsUri = null;
        if (rFetchLogs) {
            logsUri = RunLogs.fetchOrWarn(runContext, client, rStackId, target.id());
        }
        var output = Output.builder()
            .stackId(rStackId)
            .runId(target.id())
            .state(target.state())
            .title(target.title())
            .branch(target.branch())
            .commit(target.commit() == null ? null : target.commit().hash())
            .triggeredBy(target.triggeredBy())
            .logsUri(logsUri)
            .build();
        return Optional.of(TriggerService.generateExecution(this, conditionContext, context, output));
    }

    // Each segment is length-prefixed so that ("ab", "c") and ("a", "bc") cannot share a key.
    // The watched states are part of the key, so changing them takes a fresh baseline.
    static String watermarkKey(String flowId, String triggerId, String stack, RunType runType, List<RunState> states) {
        var watched = states.isEmpty() ? "default" : states.stream().map(Enum::name).sorted().collect(Collectors.joining("."));
        return "spacelift_watermark_%d_%s_%d_%s_%d_%s_%d_%s_%d_%s".formatted(
            flowId.length(), flowId, triggerId.length(), triggerId, stack.length(), stack, runType.name().length(), runType, watched.length(), watched);
    }

    private static String entry(RunNode run) {
        return "%s:%s".formatted(run.id(), run.state());
    }

    // A failed read must not look like a first poll, which would drop the runs seen so far without firing them.
    private static Set<String> readDelivered(KVStore kv, String key) {
        try {
            var stored = kv.getValue(key);
            if (stored.isEmpty()) {
                return null;
            }
            if (!(stored.get().value() instanceof Collection<?> entries)) {
                throw new IllegalStateException("expected a list but found %s".formatted(stored.get().value()));
            }
            return entries.stream().map(String::valueOf).collect(Collectors.toCollection(HashSet::new));
        } catch (Exception e) {
            throw new IllegalStateException("Could not read the trigger watermark '%s' from the namespace KV store, refusing to treat it as a first poll: %s".formatted(key, e.getMessage()), e);
        }
    }

    private static void persistDelivered(KVStore kv, String key, Set<String> entries) {
        try {
            kv.put(key, new KVValueAndMetadata(new KVMetadata(null, (Instant) null), List.copyOf(entries)));
        } catch (Exception e) {
            throw new IllegalStateException("Could not save the trigger watermark '%s' in the namespace KV store, the next poll would fire the same run again: %s".formatted(key, e.getMessage()), e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RunNode(String id, String state, boolean finished, String title, String branch, CommitNode commit, String triggeredBy) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CommitNode(String hash) {
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Stack ID", description = "ID of the stack the run belongs to.")
        private final String stackId;

        @Schema(title = "Run ID", description = "ID of the run that fired the trigger.")
        private final String runId;

        @Schema(title = "Run state", description = "State of the run when it fired the trigger.")
        private final String state;

        @Schema(title = "Run title", description = "Title of the run, usually the commit message.")
        private final String title;

        @Schema(title = "Branch", description = "Branch the run used.")
        private final String branch;

        @Schema(title = "Commit", description = "Hash of the commit the run used.")
        private final String commit;

        @Schema(title = "Triggered by", description = "User or system that started the run. Empty for a run started by a Git commit.")
        private final String triggeredBy;

        @Schema(title = "Logs URI", description = "URI of the run logs in internal storage. Absent when `fetchLogs` is `false` or the logs could not be fetched.")
        private final URI logsUri;
    }
}
