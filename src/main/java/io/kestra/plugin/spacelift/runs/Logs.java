package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.SpaceliftClient;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.util.List;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get the logs of a Spacelift run",
    description = """
        Stores the logs of a run in one plain text file in internal storage, with a `=== PHASE ===` line before the logs of each phase, oldest first. \
        The logs are not copied to the execution logs because they can be large and may contain sensitive values. \
        Without `runId`, the latest tracked run of the stack is used. \
        A run still in progress returns the logs available so far without waiting. \
        Phases whose logs are past the Spacelift retention period are skipped with a warning."""
)
@Plugin(
    examples = {
        @Example(
            title = "Classify the logs of the latest failed run with a script",
            full = true,
            code = """
                id: spacelift_classify_failure
                namespace: company.team

                tasks:
                  - id: get_logs
                    type: io.kestra.plugin.spacelift.runs.Logs
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod

                  - id: classify
                    type: io.kestra.plugin.scripts.python.Script
                    inputFiles:
                      run.log: "{{ outputs.get_logs.uri }}"
                    script: |
                      log = open("run.log").read()
                      print("retryable" if "Failed to download module" in log else "needs a human")
                """
        ),
        @Example(
            title = "Get only the planning logs of a given run",
            full = true,
            code = """
                id: spacelift_planning_logs
                namespace: company.team

                tasks:
                  - id: planning_logs
                    type: io.kestra.plugin.spacelift.runs.Logs
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    runId: 01KABCDEFGHJKMNPQRSTVWXYZ0
                    phases:
                      - PLANNING

                  - id: log_size
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.planning_logs.lineCount }} lines stored in {{ outputs.planning_logs.uri }}"
                """
        )
    }
)
public class Logs extends AbstractStackTask implements RunnableTask<Logs.Output> {
    private static final String LATEST_RUN_QUERY = "query LatestRun($stack: ID!) { stack(id: $stack) { runs { id type } } }";

    @Schema(title = "Run ID", description = "ID of the run. Defaults to the latest tracked run of the stack.")
    @PluginProperty(group = "main")
    private Property<String> runId;

    @Schema(
        title = "Phases",
        description = "Phases to include, for example `PLANNING` or `APPLYING`. Defaults to every phase that has logs."
    )
    @PluginProperty(group = "processing")
    private Property<List<RunState>> phases;

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunId = runContext.render(runId).as(String.class).filter(StringUtils::isNotBlank).orElse(null);
        var rPhases = runContext.render(phases).asList(RunState.class);

        try (var client = client(runContext)) {
            if (rRunId == null) {
                rRunId = latestRunId(client, rStackId);
            }
            return RunLogs.fetch(runContext, client, rStackId, rRunId, rPhases);
        }
    }

    private static String latestRunId(SpaceliftClient client, String rStackId) throws Exception {
        var stack = client.query(LATEST_RUN_QUERY, Map.of("stack", rStackId)).path("stack");
        if (stack.isMissingNode() || stack.isNull()) {
            throw notFound(rStackId);
        }
        for (var run : stack.path("runs")) {
            if (RunType.TRACKED.name().equals(run.path("type").asText())) {
                return run.path("id").asText();
            }
        }
        throw new IllegalStateException("Stack '%s' has no tracked runs yet, so there are no logs to fetch. Start a run or set runId".formatted(rStackId));
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Logs URI", description = "URI of the log file in internal storage.")
        private final URI uri;

        @Schema(title = "Run ID", description = "ID of the run the logs belong to. Useful when `runId` was not set.")
        private final String runId;

        @Schema(title = "Run state", description = "State of the run when its logs were read.")
        private final String state;

        @Schema(title = "Phases", description = "Phases included in the file, oldest first. A phase without logs is not listed.")
        private final List<String> phases;

        @Schema(title = "Line count", description = "Number of log lines in the file, not counting the phase header lines.")
        private final Long lineCount;
    }
}
