package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.VoidOutput;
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
    title = "Unlock a Spacelift stack",
    description = "Releases the lock on a stack so that runs can be started on it again."
)
@Plugin(
    examples = {
        @Example(
            title = "Unlock a stack after maintenance",
            full = true,
            code = """
                id: spacelift_unlock_stack
                namespace: company.team

                tasks:
                  - id: unlock
                    type: io.kestra.plugin.spacelift.stacks.Unlock
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                """
        )
    }
)
public class Unlock extends AbstractStackTask implements RunnableTask<VoidOutput> {
    private static final String MUTATION = "mutation StackUnlock($stack: ID!) { stackUnlock(id: $stack) { id } }";

    @Override
    public VoidOutput run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);

        try (var client = client(runContext)) {
            client.query(MUTATION, Map.of("stack", rStackId));
        }
        runContext.logger().info("Unlocked stack {}.", rStackId);
        return null;
    }
}
