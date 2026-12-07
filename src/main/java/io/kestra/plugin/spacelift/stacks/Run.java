package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.runs.AbstractWaitableRunTask;
import io.kestra.plugin.spacelift.runs.RunOutcome;
import io.kestra.plugin.spacelift.runs.RunType;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.HashMap;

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
        which is when a run needs a decision. A stack with autodeploy confirms by itself, so the wait goes on to the final state. \
        If the run is still going after `maxDuration`, the task fails but the run keeps running in Spacelift.

        The task state follows the run: a `FAILED` run fails the task, a `CANCELED`, `DISCARDED` or `STOPPED` run ends it as a warning, \
        and every other state is a success. The outputs `runId`, `state` and `logsUri` are returned in all cases, so a failure branch can still use them. \
        With `fetchLogs`, the logs of the run are stored in internal storage once the wait is over, including for a failed run. \
        If the execution is killed, or the task `timeout` is reached, while the task waits for the run, the run is cancelled, discarded or stopped, depending on its state. A kill after the wait, during the log fetch, leaves the run alone."""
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
public class Run extends AbstractWaitableRunTask {
    private static final String TRIGGER_MUTATION = "mutation RunTrigger($stack: ID!, $sha: String, $type: RunType) { runTrigger(stack: $stack, commitSha: $sha, runType: $type) { id } }";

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

    @Override
    public RunOutcome run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunType = runContext.render(runType).as(RunType.class).orElse(RunType.TRACKED);
        var rCommitSha = runContext.render(commitSha).as(String.class).orElse(null);
        var settings = renderWaitSettings(runContext);
        if (hasBeenKilled()) {
            return RunOutcome.builder().build();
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
            runContext.logger().info("Started a {} run {} on stack {}. View it in Spacelift: {}", rRunType, runId, rStackId, client.runUrl(rStackId, runId));

            return followRun(runContext, client, rStackId, runId, settings);
        }
    }
}
