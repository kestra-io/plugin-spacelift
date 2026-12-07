package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.AbstractSpaceliftTask;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractStackDefinition extends AbstractSpaceliftTask {
    static final String VENDOR_CONFIG = "vendorConfig";

    @Schema(title = "VCS provider", description = "Version control provider of the repository, for example `GITHUB`.")
    @PluginProperty(group = "source")
    protected Property<VcsProvider> provider;

    @Schema(title = "Project root", description = "Directory of the repository the stack works in.")
    @PluginProperty(group = "source")
    protected Property<String> projectRoot;

    @Schema(title = "Space ID", description = "ID of the space the stack belongs to.")
    @PluginProperty(group = "main")
    protected Property<String> space;

    @Schema(title = "Stack description", description = "Free-text description shown on the stack.")
    @PluginProperty(group = "main")
    protected Property<String> stackDescription;

    @Schema(title = "Labels", description = "Labels attached to the stack.")
    @PluginProperty(group = "main")
    protected Property<List<String>> labels;

    @Schema(title = "Administrative", description = "Whether the stack can manage other stacks and Spacelift resources.")
    @PluginProperty(group = "advanced")
    protected Property<Boolean> administrative;

    @Schema(title = "Autodeploy", description = "Whether Spacelift applies a planned change without waiting for a confirmation.")
    @PluginProperty(group = "advanced")
    protected Property<Boolean> autodeploy;

    @Schema(title = "Autoretry", description = "Whether Spacelift retries a run that was invalidated by a newer commit.")
    @PluginProperty(group = "advanced")
    protected Property<Boolean> autoretry;

    @Schema(title = "Worker pool ID", description = "ID of the private worker pool that runs the stack. Leave unset to use the public worker pool.")
    @PluginProperty(group = "execution")
    protected Property<String> workerPool;

    @Schema(title = "Runner image", description = "Docker image the runs execute in.")
    @PluginProperty(group = "execution")
    protected Property<String> runnerImage;

    @Schema(
        title = "Additional stack input",
        description = """
            Any other field of the Spacelift `StackInput`, such as `vendorConfig`, `vcsIntegrationId` or hooks. \
            These values are applied last and override the properties above."""
    )
    @PluginProperty(group = "advanced")
    protected Property<Map<String, Object>> input;

    protected Map<String, Object> definition(RunContext runContext) throws IllegalVariableEvaluationException {
        var result = new LinkedHashMap<String, Object>();
        put(result, "provider", runContext.render(provider).as(VcsProvider.class).map(Enum::name).orElse(null));
        put(result, "projectRoot", runContext.render(projectRoot).as(String.class).orElse(null));
        put(result, "space", runContext.render(space).as(String.class).orElse(null));
        put(result, "description", runContext.render(stackDescription).as(String.class).orElse(null));
        var rLabels = runContext.render(labels).asList(String.class);
        put(result, "labels", rLabels.isEmpty() ? null : rLabels);
        put(result, "administrative", runContext.render(administrative).as(Boolean.class).orElse(null));
        put(result, "autodeploy", runContext.render(autodeploy).as(Boolean.class).orElse(null));
        put(result, "autoretry", runContext.render(autoretry).as(Boolean.class).orElse(null));
        put(result, "workerPool", runContext.render(workerPool).as(String.class).orElse(null));
        put(result, "runnerImage", runContext.render(runnerImage).as(String.class).orElse(null));
        return result;
    }

    protected Map<String, Object> additionalInput(RunContext runContext) throws IllegalVariableEvaluationException {
        return runContext.render(input).asMap(String.class, Object.class);
    }

    // Spacelift keeps the owner and the repository name apart, the last slash splits them so that GitLab subgroups work.
    protected static void putRepository(Map<String, Object> target, String repository) {
        var slash = repository.lastIndexOf('/');
        if (slash <= 0 || slash == repository.length() - 1) {
            throw new IllegalArgumentException("repository must be written owner/repository, such as my-org/infrastructure, got '%s'".formatted(repository));
        }
        target.put("namespace", repository.substring(0, slash));
        target.put("repository", repository.substring(slash + 1));
    }

    // Returns the user vendorConfig as a map, after checking it only holds the key of the vendor the stack uses.
    protected static Map<?, ?> requireVendorKey(Object userConfig, String key) {
        var provided = userConfig instanceof Map<?, ?> map ? map : Map.of();
        if (provided.keySet().stream().anyMatch(name -> !key.equals(String.valueOf(name)))) {
            throw new IllegalArgumentException("input.vendorConfig has settings for %s but the stack uses '%s', use input.vendorConfig.%s only".formatted(provided.keySet(), key, key));
        }
        return provided;
    }

    protected static Map<String, Object> deepMerge(Map<?, ?> base, Map<?, ?> override) {
        var result = new LinkedHashMap<String, Object>();
        base.forEach((key, value) -> result.put(String.valueOf(key), value));
        override.forEach((key, value) -> {
            var existing = result.get(String.valueOf(key));
            result.put(String.valueOf(key), existing instanceof Map<?, ?> existingMap && value instanceof Map<?, ?> valueMap ? deepMerge(existingMap, valueMap) : value);
        });
        return result;
    }

    protected static void put(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }
}
