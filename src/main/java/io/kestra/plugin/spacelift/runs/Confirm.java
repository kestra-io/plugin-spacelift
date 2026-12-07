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
    title = "Confirm a Spacelift run",
    description = """
        Confirms a run that is waiting in `UNCONFIRMED`, which applies the changes it planned. \
        The run must be named explicitly, so that a flow only confirms the run it reviewed. \
        The task fails when the run is in another state. A confirmed run cannot be stopped, and the task never retries the confirmation."""
)
@Plugin(
    examples = {
        @Example(
            title = "Confirm a run only when its plan deletes nothing, discard it otherwise",
            full = true,
            code = """
                id: spacelift_review_plan
                namespace: company.team

                tasks:
                  - id: plan
                    type: io.kestra.plugin.spacelift.stacks.Run
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    wait: true

                  - id: changes
                    type: io.kestra.plugin.spacelift.runs.Changes
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    runId: "{{ outputs.plan.runId }}"

                  - id: decide
                    type: io.kestra.plugin.core.flow.If
                    condition: "{{ outputs.changes.deleteCount == 0 }}"
                    then:
                      - id: confirm
                        type: io.kestra.plugin.spacelift.runs.Confirm
                        endpoint: https://my-account.app.spacelift.io
                        apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                        apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                        stackId: infra-prod
                        runId: "{{ outputs.plan.runId }}"
                        note: "Confirmed by Kestra: the plan deletes nothing"
                    else:
                      - id: discard
                        type: io.kestra.plugin.spacelift.runs.Discard
                        endpoint: https://my-account.app.spacelift.io
                        apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                        apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                        stackId: infra-prod
                        runId: "{{ outputs.plan.runId }}"
                        note: "Discarded by Kestra: the plan deletes resources"
                """
        )
    }
)
public class Confirm extends AbstractRunDecisionTask {
    private static final String MUTATION = "mutation RunConfirm($stack: ID!, $run: ID, $note: String) { runConfirm(stack: $stack, run: $run, note: $note) { id state } }";

    @Override
    protected String mutation() {
        return MUTATION;
    }

    @Override
    protected String mutationField() {
        return "runConfirm";
    }

    @Override
    protected String pastTense() {
        return "Confirmed";
    }

    @Override
    protected boolean isAllowedIn(String state) {
        return RunState.UNCONFIRMED.name().equals(state);
    }

    @Override
    protected String refusal(String runId, String stackId, String state) {
        return "Run '%s' on stack '%s' is %s, only a run in UNCONFIRMED can be confirmed.".formatted(runId, stackId, state);
    }
}
