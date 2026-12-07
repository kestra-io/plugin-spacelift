package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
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
    title = "Discard a Spacelift run",
    description = """
        Discards a run that has not started applying, for example a queued run or one waiting for confirmation. \
        The run must be named explicitly, so that a flow only discards the run it reviewed. \
        The task fails when the run is in another state."""
)
@Plugin(
    examples = {
        @Example(
            title = "Discard a run with a note",
            full = true,
            code = """
                id: spacelift_discard_run
                namespace: company.team

                tasks:
                  - id: discard
                    type: io.kestra.plugin.spacelift.runs.Discard
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    runId: 01KABCDEFGHJKMNPQRSTVWXYZ0
                    note: "Discarded by Kestra: the plan deletes resources"
                """
        )
    }
)
public class Discard extends AbstractRunDecisionTask {
    @Override
    protected String mutation() {
        return AbstractWaitableRunTask.DISCARD_MUTATION;
    }

    @Override
    protected String mutationField() {
        return "runDiscard";
    }

    @Override
    protected String pastTense() {
        return "Discarded";
    }

    @Override
    protected boolean isAllowedIn(String state) {
        return RunState.of(state).filter(RunState::isDiscardable).isPresent();
    }

    @Override
    protected String refusal(String runId, String stackId, String state) {
        return "Run '%s' on stack '%s' is %s and can no longer be discarded.".formatted(runId, stackId, state);
    }
}
