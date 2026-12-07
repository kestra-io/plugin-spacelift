package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Builder
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class StackFilters {
    @Schema(
        title = "Repository",
        description = "Keep stacks from any of these repositories, written as `owner/repo`. The match is exact, so a bare repository name or a part of it matches nothing."
    )
    @PluginProperty(group = "processing")
    private Property<List<String>> repository;

    @Schema(title = "Name", description = "Keep stacks whose name is exactly one of these.")
    @PluginProperty(group = "processing")
    private Property<List<String>> name;

    @Schema(title = "Labels", description = "Keep stacks that have any of these labels.")
    @PluginProperty(group = "processing")
    private Property<List<String>> labels;

    @Schema(title = "State", description = "Keep stacks in any of these states, for example `FAILED` or `UNCONFIRMED`.")
    @PluginProperty(group = "processing")
    private Property<List<StackState>> state;

    @Schema(title = "Space", description = "Keep stacks in any of these spaces, given as space IDs such as `root`.")
    @PluginProperty(group = "processing")
    private Property<List<String>> space;

    @Schema(title = "Drifted", description = "Keep only drifted stacks (`true`) or only stacks without drift (`false`).")
    @PluginProperty(group = "processing")
    private Property<Boolean> drifted;

    @Schema(title = "Branch", description = "Keep stacks tracking any of these branches.")
    @PluginProperty(group = "processing")
    private Property<List<String>> branch;

    @Schema(title = "Project root", description = "Keep stacks using any of these project roots.")
    @PluginProperty(group = "processing")
    private Property<List<String>> projectRoot;

    @Schema(title = "Commit", description = "Keep stacks tracking any of these commit hashes.")
    @PluginProperty(group = "processing")
    private Property<List<String>> commit;

    @Schema(title = "Vendor", description = "Keep stacks using any of these infrastructure-as-code vendors.")
    @PluginProperty(group = "processing")
    private Property<List<Vendor>> vendor;

    @Schema(title = "Worker pool", description = "Keep stacks running on any of these worker pools.")
    @PluginProperty(group = "processing")
    private Property<List<String>> workerPool;

    @Schema(title = "Administrative", description = "Keep only administrative stacks (`true`) or only non-administrative ones (`false`).")
    @PluginProperty(group = "processing")
    private Property<Boolean> administrative;

    @Schema(title = "Locked", description = "Keep only locked stacks (`true`) or only unlocked ones (`false`).")
    @PluginProperty(group = "processing")
    private Property<Boolean> locked;

    @Schema(title = "Search", description = "Free-text search applied by Spacelift across stack fields.")
    @PluginProperty(group = "processing")
    private Property<String> search;

    @Schema(
        title = "Raw predicates",
        description = """
            Search predicates sent to Spacelift as they are, for fields without a dedicated filter. \
            Each item has a `field` and a `constraint`, for example \
            `{field: "autodeploy", constraint: {booleanEquals: [true]}}`."""
    )
    @PluginProperty(group = "advanced")
    private Property<List<Map<String, Object>>> predicates;

    List<Map<String, Object>> toPredicates(RunContext runContext) throws IllegalVariableEvaluationException {
        var result = new ArrayList<Map<String, Object>>();
        addStrings(result, "repository", strings(runContext, repository));
        addStrings(result, "name", strings(runContext, name));
        addStrings(result, "label", strings(runContext, labels));
        add(result, "space", "hierarchyNodeValueEquals", strings(runContext, space));
        addStrings(result, "branch", strings(runContext, branch));
        addStrings(result, "projectRoot", strings(runContext, projectRoot));
        addStrings(result, "commit", strings(runContext, commit));
        addStrings(result, "workerPool", strings(runContext, workerPool));
        addEnums(result, "state", values(runContext, state, StackState.class, Enum::name));
        addEnums(result, "vendor", values(runContext, vendor, Vendor.class, Vendor::apiValue));
        addBoolean(result, "administrative", runContext, administrative);
        addBoolean(result, "locked", runContext, locked);
        addBoolean(result, "drifted", runContext, drifted);

        result.addAll(runContext.render(predicates).asList(Map.class));
        return result;
    }

    String toSearch(RunContext runContext) throws IllegalVariableEvaluationException {
        return runContext.render(search).as(String.class).filter(value -> !value.isBlank()).orElse(null);
    }

    private static List<String> strings(RunContext runContext, Property<List<String>> property) throws IllegalVariableEvaluationException {
        return runContext.render(property).asList(String.class);
    }

    private static <E extends Enum<E>> List<String> values(RunContext runContext, Property<List<E>> property, Class<E> type, Function<E, String> apiValue) throws IllegalVariableEvaluationException {
        return runContext.render(property).asList(type).stream().map(apiValue).toList();
    }

    private static void addStrings(List<Map<String, Object>> result, String field, List<String> values) {
        add(result, field, "stringMatches", values);
    }

    private static void addEnums(List<Map<String, Object>> result, String field, List<String> values) {
        add(result, field, "enumEquals", values);
    }

    private static void addBoolean(List<Map<String, Object>> result, String field, RunContext runContext, Property<Boolean> property) throws IllegalVariableEvaluationException {
        runContext.render(property).as(Boolean.class).ifPresent(value -> add(result, field, "booleanEquals", List.of(value)));
    }

    private static void add(List<Map<String, Object>> result, String field, String constraint, List<?> values) {
        if (!values.isEmpty()) {
            result.add(Map.of("field", field, "constraint", Map.of(constraint, values)));
        }
    }
}
