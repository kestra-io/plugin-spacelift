package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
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

import java.util.HashMap;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Lock a Spacelift stack",
    description = "Locks the stack so that no other user can start runs on it until it is unlocked."
)
@Plugin(
    examples = {
        @Example(
            title = "Lock a stack during a maintenance window",
            full = true,
            code = """
                id: spacelift_lock_stack
                namespace: company.team

                tasks:
                  - id: lock
                    type: io.kestra.plugin.spacelift.stacks.Lock
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    note: "Locked by Kestra for the database migration"
                """
        )
    }
)
public class Lock extends AbstractStackTask implements RunnableTask<VoidOutput> {
    private static final String MUTATION = "mutation StackLock($stack: ID!, $note: String) { stackLock(id: $stack, note: $note) { id } }";

    @Schema(title = "Lock note", description = "Reason shown on the stack while it is locked.")
    @PluginProperty(group = "main")
    private Property<String> note;

    @Override
    public VoidOutput run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rNote = runContext.render(note).as(String.class).orElse(null);

        try (var client = client(runContext)) {
            var variables = new HashMap<String, Object>();
            variables.put("stack", rStackId);
            variables.put("note", rNote);
            client.query(MUTATION, variables);
        }
        runContext.logger().info("Locked stack {}.", rStackId);
        return null;
    }
}
