package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Retry a Spacelift run",
    description = """
        Retries an existing run in Spacelift, which creates a new run, and returns the ID of the new run. \
        This is not a Kestra task retry: running the `stacks.Run` task again would start a different run. \
        The task fails when Spacelift reports that the run cannot be retried. \
        Whether to retry, and how many times, is left to the flow. \
        With `wait` set to `true`, the task waits until the new run reaches a final state or `UNCONFIRMED`, like `stacks.Run`, \
        and the task state follows the new run: a `FAILED` run fails the task, a `CANCELED`, `DISCARDED` or `STOPPED` run ends it as a warning. \
        If the execution is killed, or the task `timeout` is reached, while the task waits for the new run, the run is cancelled, discarded or stopped, depending on its state. A kill after the wait, during the log fetch, leaves the run alone."""
)
@Plugin(
    examples = {
        @Example(
            title = "Retry the latest run of a stack when it failed and can be retried",
            full = true,
            code = """
                id: spacelift_retry_failed_run
                namespace: company.team

                tasks:
                  - id: latest
                    type: io.kestra.plugin.spacelift.runs.List
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    limit: 1
                    fetchType: FETCH

                  - id: retry_if_possible
                    type: io.kestra.plugin.core.flow.If
                    condition: "{{ outputs.latest.rows[0].state == 'FAILED' and outputs.latest.rows[0].canRetry }}"
                    then:
                      - id: retry
                        type: io.kestra.plugin.spacelift.runs.Retry
                        endpoint: https://my-account.app.spacelift.io
                        apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                        apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                        stackId: infra-prod
                        runId: "{{ outputs.latest.rows[0].id }}"
                        wait: true
                """
        )
    }
)
public class Retry extends AbstractWaitableRunTask {
    private static final String RUN_FIELDS = "id state canRetry";
    private static final String MUTATION = "mutation RunRetry($stack: ID!, $run: ID!) { runRetry(stack: $stack, run: $run) { id } }";

    @Schema(title = "Run ID", description = "ID of the run to retry, as shown in the run URL. The task returns the ID of the new run.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> runId;

    @Override
    public RunOutcome run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunId = runContext.render(runId).as(String.class)
            .filter(StringUtils::isNotBlank)
            .orElseThrow(() -> new IllegalArgumentException("runId is required, copy it from the run URL in Spacelift"));
        var settings = renderWaitSettings(runContext);
        if (hasBeenKilled()) {
            return RunOutcome.builder().build();
        }

        try (var client = client(runContext)) {
            var run = AbstractRunTask.readRun(client, rStackId, rRunId, RUN_FIELDS);
            if (!run.path("canRetry").asBoolean(false)) {
                throw new IllegalStateException("Run '%s' on stack '%s' is %s and Spacelift reports that it cannot be retried. Check the run in Spacelift: %s"
                    .formatted(rRunId, rStackId, run.path("state").asText(), client.runUrl(rStackId, rRunId)));
            }

            var newRunId = client.query(MUTATION, Map.of("stack", rStackId, "run", rRunId)).path("runRetry").path("id").asText(null);
            if (newRunId == null) {
                throw new IllegalStateException("Spacelift did not return a run ID when retrying run '%s' on stack '%s', check the stack in Spacelift before retrying again".formatted(rRunId, rStackId));
            }
            runContext.logger().info("Retried run {} on stack {} as run {}. View it in Spacelift: {}", rRunId, rStackId, newRunId, client.runUrl(rStackId, newRunId));

            return followRun(runContext, client, rStackId, newRunId, settings);
        }
    }
}
