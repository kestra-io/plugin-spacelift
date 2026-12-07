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
import lombok.Builder;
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
    title = "Delete a Spacelift stack",
    description = """
        Deletes a stack. Spacelift removes it asynchronously, so it can still be listed for a short time after this task ends. \
        With `destroyResources` set to `true`, Spacelift also destroys the resources the stack manages. This cannot be undone."""
)
@Plugin(
    examples = {
        @Example(
            title = "Delete a temporary stack and destroy its resources",
            full = true,
            code = """
                id: spacelift_delete_stack
                namespace: company.team

                tasks:
                  - id: delete
                    type: io.kestra.plugin.spacelift.stacks.Delete
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: preview-pr-42
                    destroyResources: true
                """
        )
    }
)
public class Delete extends AbstractStackTask implements RunnableTask<VoidOutput> {
    private static final String MUTATION = "mutation StackDelete($id: ID!, $destroyResources: Boolean) { stackDelete(id: $id, destroyResources: $destroyResources) { id } }";

    @Schema(
        title = "Destroy resources",
        description = "Whether Spacelift also destroys the resources managed by the stack. Defaults to `false`, which only removes the stack."
    )
    @Builder.Default
    @PluginProperty(group = "execution")
    private Property<Boolean> destroyResources = Property.ofValue(false);

    @Override
    public VoidOutput run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rDestroyResources = runContext.render(destroyResources).as(Boolean.class).orElse(false);

        try (var client = client(runContext)) {
            client.query(MUTATION, Map.of("id", rStackId, "destroyResources", rDestroyResources));
        }
        runContext.logger().info("Deleted stack {}{}.", rStackId, rDestroyResources ? " and destroyed its resources" : "");
        return null;
    }
}
