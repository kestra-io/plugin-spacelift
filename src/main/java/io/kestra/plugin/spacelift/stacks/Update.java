package io.kestra.plugin.spacelift.stacks;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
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
    title = "Update a Spacelift stack",
    description = """
        Changes the settings that are set and keeps the others. \
        Spacelift replaces the whole stack definition on update, so this task reads the current definition, including the vendor configuration, and sends it back with your changes. \
        The vendor itself cannot be changed."""
)
@Plugin(
    examples = {
        @Example(
            title = "Turn on autodeploy and add a label",
            full = true,
            code = """
                id: spacelift_update_stack
                namespace: company.team

                tasks:
                  - id: update_stack
                    type: io.kestra.plugin.spacelift.stacks.Update
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: network-staging
                    autodeploy: true
                    labels:
                      - staging
                      - network
                """
        )
    }
)
public class Update extends AbstractStackDefinition implements RunnableTask<StackSummary> {
    private static final String CURRENT_QUERY = """
        query StackDefinition($id: ID!) {
          stack(id: $id) {
            administrative autodeploy autoretry branch description labels localPreviewEnabled name namespace projectRoot
            protectFromDeletion repository runnerImage space githubActionDeploy enableWellKnownSecretMasking
            enableSensitiveOutputUpload isDisabled skipVendorBinaryDownload terraformVersion provider repositoryURL additionalProjectGlobs
            gitSparseCheckoutPaths workerPool { id } vcsIntegration { id }
            vendorConfig {
              __typename
              ... on StackConfigVendorTerraform { version workspace useSmartSanitization externalStateAccessEnabled workflowTool }
              ... on StackConfigVendorOpenTofu { version workspace useSmartSanitization externalStateAccessEnabled concise enableCPUProfiling openTofuWorkflowTool: workflowTool }
              ... on StackConfigVendorPulumi { loginURL stackName }
              ... on StackConfigVendorTerragrunt { terraformVersion terragruntVersion useRunAll useSmartSanitization tool useStateManagement skipReplan prefixResourceNamesWithModuleName }
              ... on StackConfigVendorKubernetes { namespace kubectlVersion kubernetesWorkflowTool }
              ... on StackConfigVendorAnsible { playbook }
              ... on StackConfigVendorCloudFormation { entryTemplateFile templateBucket stackName region }
            }
            hooks { afterApply afterDestroy afterInit afterPerform afterPlan afterRun beforeApply beforeDestroy beforeInit beforePerform beforePlan }
          }
        }""";
    private static final String OPEN_TOFU_ALIAS = "openTofuWorkflowTool";
    private static final String MUTATION = "mutation StackUpdate($id: ID!, $input: StackInput!) { stackUpdate(id: $id, input: $input) { %s } }"
        .formatted(StackSummary.FIELDS);

    @Schema(title = "Stack ID", description = "ID (slug) of the stack to update.")
    @NotNull
    @PluginProperty(group = "main")
    private Property<String> stackId;

    @Schema(title = "Stack name", description = "New display name of the stack.")
    @PluginProperty(group = "main")
    private Property<String> name;

    @Schema(title = "Repository", description = "Source repository as `owner/repository`, such as `my-org/infrastructure`.")
    @PluginProperty(group = "source")
    private Property<String> repository;

    @Schema(title = "Branch", description = "Branch of the repository the stack tracks.")
    @PluginProperty(group = "source")
    private Property<String> branch;

    @Override
    public StackSummary run(RunContext runContext) throws Exception {
        var rStackId = AbstractStackTask.renderStackId(runContext, stackId);

        try (var client = client(runContext)) {
            var current = client.query(CURRENT_QUERY, Map.of("id", rStackId)).path("stack");
            if (current.isMissingNode() || current.isNull()) {
                throw AbstractStackTask.notFound(rStackId);
            }

            var rInput = currentDefinition(current);
            put(rInput, "name", runContext.render(name).as(String.class).orElse(null));
            runContext.render(repository).as(String.class).ifPresent(value -> putRepository(rInput, value));
            put(rInput, "branch", runContext.render(branch).as(String.class).orElse(null));
            rInput.putAll(definition(runContext));
            var rAdditionalInput = additionalInput(runContext);
            var currentVendorConfig = rInput.get(VENDOR_CONFIG);
            rInput.putAll(rAdditionalInput);
            // A partial vendorConfig, such as only the version, must not wipe the other vendor settings.
            if (currentVendorConfig instanceof Map<?, ?> currentConfig && rAdditionalInput.get(VENDOR_CONFIG) instanceof Map<?, ?> override) {
                requireVendorKey(override, String.valueOf(currentConfig.keySet().iterator().next()));
                rInput.put(VENDOR_CONFIG, deepMerge(currentConfig, override));
            }
            // Spacelift refuses a VCS integration ID for a GitHub repository.
            if (VcsProvider.GITHUB.name().equals(rInput.get("provider"))) {
                rInput.remove("vcsIntegrationId");
            }

            var stack = client.query(MUTATION, Map.of("id", rStackId, "input", rInput)).path("stackUpdate");
            if (stack.isMissingNode() || stack.isNull()) {
                throw new IllegalStateException("Spacelift did not return the updated stack, check in Spacelift before retrying");
            }
            runContext.logger().info("Updated stack {}. View it in Spacelift: {}", rStackId, client.stackUrl(rStackId));
            return StackSummary.from(stack);
        }
    }

    private static Map<String, Object> currentDefinition(JsonNode current) {
        var result = new LinkedHashMap<String, Object>();
        current.properties().forEach(field -> {
            var value = field.getValue();
            switch (field.getKey()) {
                case "hooks" -> value.properties().forEach(hook -> putNode(result, hook.getKey(), hook.getValue()));
                case "workerPool" -> putNode(result, "workerPool", value.path("id"));
                case VENDOR_CONFIG -> {
                    if (value.isNull() || value.isMissingNode()) {
                        break;
                    }
                    var typename = value.path("__typename").asText(null);
                    // Sending no vendorConfig would make Spacelift reset the stack to Terraform.
                    var vendor = Vendor.fromTypename(typename).orElseThrow(() -> new IllegalStateException(
                        "The stack uses the vendor configuration '%s', which this plugin does not know. Set input.vendorConfig with its full settings or upgrade the plugin".formatted(typename)));
                    var config = new LinkedHashMap<String, Object>();
                    value.properties().stream()
                        .filter(entry -> !"__typename".equals(entry.getKey()))
                        .forEach(entry -> putNode(config, OPEN_TOFU_ALIAS.equals(entry.getKey()) ? "workflowTool" : entry.getKey(), entry.getValue()));
                    result.put(VENDOR_CONFIG, Map.of(vendor.inputKey(), config));
                }
                case "vcsIntegration" -> putNode(result, "vcsIntegrationId", value.path("id"));
                default -> putNode(result, field.getKey(), value);
            }
        });
        return result;
    }

    private static void putNode(Map<String, Object> target, String key, JsonNode value) {
        if (!value.isNull() && !value.isMissingNode()) {
            target.put(key, JacksonMapper.ofJson().convertValue(value, Object.class));
        }
    }
}
