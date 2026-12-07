package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.LinkedHashMap;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Create a Spacelift stack",
    description = """
        Creates a stack from a repository and a branch and returns it. \
        Set `repository` to `owner/repository`, such as `my-org/infrastructure`, and `provider` to the VCS provider such as `GITHUB`. \
        Without `vendor`, Spacelift creates a Terraform stack. Settings without a dedicated property, such as the settings of a vendor, go in `input`."""
)
@Plugin(
    examples = {
        @Example(
            title = "Create a stack for a repository",
            full = true,
            code = """
                id: spacelift_create_stack
                namespace: company.team

                tasks:
                  - id: create_stack
                    type: io.kestra.plugin.spacelift.stacks.Create
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    name: network-staging
                    repository: my-org/infrastructure
                    provider: GITHUB
                    vendor: OPENTOFU
                    branch: main
                    projectRoot: network
                    space: root
                    labels:
                      - staging
                    autodeploy: false
                """
        )
    }
)
public class Create extends AbstractStackDefinition implements RunnableTask<StackSummary> {
    private static final String MUTATION = "mutation StackCreate($input: StackInput!, $manageState: Boolean!) { stackCreate(input: $input, manageState: $manageState) { %s } }"
        .formatted(StackSummary.FIELDS);

    @Schema(title = "Stack name", description = "Display name of the stack.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Repository", description = "Source repository as `owner/repository`. Everything before the last slash is the owner, so GitLab subgroups such as `group/subgroup/repository` work.")
    @NotNull
    @PluginProperty(group = "source")
    private Property<String> repository;

    @Schema(title = "Branch", description = "Branch of the repository the stack tracks.")
    @NotNull
    @PluginProperty(group = "source")
    private Property<String> branch;

    @Schema(
        title = "Vendor",
        description = """
            Infrastructure-as-code tool of the stack. Defaults to Terraform when unset. \
            It cannot be changed after the stack is created. \
            Pulumi (`loginURL`, `stackName`), Kubernetes (`namespace`), Ansible (`playbook`) and CloudFormation \
            (`entryTemplateFile`, `templateBucket`, `stackName`, `region`) stacks need settings, which go in `input.vendorConfig`."""
    )
    @PluginProperty(group = "main")
    private Property<Vendor> vendor;

    @Schema(title = "Manage state in Spacelift", description = "Whether Spacelift stores the state of the stack. Defaults to `true`.")
    @Builder.Default
    @PluginProperty(group = "advanced")
    private Property<Boolean> manageState = Property.ofValue(true);

    // The settings of the user go over the defaults of the vendor, so a partial config keeps the required defaults.
    private static Map<String, Object> vendorConfig(Vendor selected, Object userConfig) {
        var key = selected.inputKey();
        var provided = userConfig instanceof Map<?, ?> map ? map : Map.of();
        if (provided.keySet().stream().anyMatch(name -> !key.equals(String.valueOf(name)))) {
            throw new IllegalArgumentException("input.vendorConfig has settings for '%s' but vendor is %s, use input.vendorConfig.%s".formatted(provided.keySet(), selected, key));
        }
        var settings = provided.get(key) instanceof Map<?, ?> map ? map : Map.of();
        var missing = selected.requiredFields().stream().filter(field -> !settings.containsKey(field)).toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("A %s stack needs %s in input.vendorConfig.%s, set them there".formatted(selected, String.join(", ", missing), key));
        }
        return Map.of(key, deepMerge(selected.defaultConfig(), settings));
    }

    @Override
    public StackSummary run(RunContext runContext) throws Exception {
        if (runContext.render(provider).as(VcsProvider.class).isEmpty()) {
            throw new IllegalArgumentException("provider is required, set it to the VCS provider of the repository such as GITHUB");
        }
        var rInput = new LinkedHashMap<String, Object>();
        put(rInput, "name", runContext.render(name).as(String.class).orElseThrow(() -> new IllegalArgumentException("name is required")));
        putRepository(rInput, runContext.render(repository).as(String.class).orElseThrow(() -> new IllegalArgumentException("repository is required")));
        put(rInput, "branch", runContext.render(branch).as(String.class).orElseThrow(() -> new IllegalArgumentException("branch is required")));
        rInput.putAll(definition(runContext));
        var rAdditionalInput = additionalInput(runContext);
        var rVendor = runContext.render(vendor).as(Vendor.class);
        rInput.putAll(rAdditionalInput);
        rVendor.ifPresent(selected -> rInput.put(VENDOR_CONFIG, vendorConfig(selected, rAdditionalInput.get(VENDOR_CONFIG))));

        var variables = Map.<String, Object>of(
            "input", rInput,
            "manageState", runContext.render(manageState).as(Boolean.class).orElse(true)
        );

        try (var client = client(runContext)) {
            var stack = client.query(MUTATION, variables).path("stackCreate");
            if (stack.isMissingNode() || stack.isNull()) {
                throw new IllegalStateException("Spacelift did not return the created stack, check in Spacelift that it exists before retrying");
            }
            var created = StackSummary.from(stack);
            runContext.logger().info("Created stack {}. View it in Spacelift: {}", created.getId(), client.stackUrl(created.getId()));
            return created;
        }
    }
}
