package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get a Spacelift stack",
    description = "Returns the state, repository, branch, drift status and blocking run of one stack. Fails when the stack does not exist or the API key cannot see it."
)
@Plugin(
    examples = {
        @Example(
            title = "Log the state of a stack",
            full = true,
            code = """
                id: spacelift_stack_state
                namespace: company.team

                tasks:
                  - id: get_stack
                    type: io.kestra.plugin.spacelift.stacks.Get
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod

                  - id: log_state
                    type: io.kestra.plugin.core.log.Log
                    message: "Stack {{ outputs.get_stack.name }} is {{ outputs.get_stack.state }}"
                """
        )
    }
)
public class Get extends AbstractStackTask implements RunnableTask<StackSummary> {
    private static final String QUERY = "query Stack($id: ID!) { stack(id: $id) { %s } }".formatted(StackSummary.FIELDS);

    @Override
    public StackSummary run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);

        try (var client = client(runContext)) {
            var stack = client.query(QUERY, Map.of("id", rStackId)).path("stack");
            if (stack.isMissingNode() || stack.isNull()) {
                throw notFound(rStackId);
            }
            var summary = StackSummary.from(stack);
            runContext.logger().info("Stack {} is in state {}.", rStackId, summary.getState());
            return summary;
        }
    }
}
