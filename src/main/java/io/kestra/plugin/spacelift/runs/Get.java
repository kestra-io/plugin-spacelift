package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a Spacelift run",
    description = "Returns the state, commit, retry and approval flags and planned change counts of one run. Fails when the stack or the run does not exist or the API key cannot see them."
)
@Plugin(
    examples = {
        @Example(
            title = "Log the state of a run",
            full = true,
            code = """
                id: spacelift_run_state
                namespace: company.team

                tasks:
                  - id: get_run
                    type: io.kestra.plugin.spacelift.runs.Get
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    runId: 01KABCDEFGHJKMNPQRSTVWXYZ0

                  - id: log_state
                    type: io.kestra.plugin.core.log.Log
                    message: "Run {{ outputs.get_run.id }} is {{ outputs.get_run.state }}"
                """
        )
    }
)
public class Get extends AbstractRunTask implements RunnableTask<RunSummary> {
    @Override
    public RunSummary run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunId = renderRunId(runContext);

        try (var client = client(runContext)) {
            var summary = RunSummary.from(readRun(client, rStackId, rRunId, RunSummary.FIELDS), client.runUrl(rStackId, rRunId));
            runContext.logger().info("Run {} on stack {} is in state {}.", rRunId, rStackId, summary.getState());
            return summary;
        }
    }
}
