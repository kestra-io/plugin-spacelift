package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.AbstractSpaceliftTask;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.apache.commons.lang3.StringUtils;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractStackTask extends AbstractSpaceliftTask {
    @Schema(title = "Stack ID", description = "ID (slug) of the stack, as shown in the stack URL.")
    @NotNull
    @PluginProperty(group = "main")
    protected Property<String> stackId;

    protected String renderStackId(RunContext runContext) throws IllegalVariableEvaluationException {
        return renderStackId(runContext, stackId);
    }

    static String renderStackId(RunContext runContext, Property<String> property) throws IllegalVariableEvaluationException {
        return runContext.render(property).as(String.class)
            .filter(StringUtils::isNotBlank)
            .orElseThrow(() -> new IllegalArgumentException("stackId is required, copy it from the stack URL in Spacelift"));
    }

    // The endpoint may or may not end with a slash.
    static String url(RunContext runContext, Property<String> endpoint, String path) throws IllegalVariableEvaluationException {
        var base = StringUtils.removeEnd(runContext.render(endpoint).as(String.class).orElse("").trim(), "/");
        return "%s/stack/%s".formatted(base, path);
    }

    static IllegalStateException notFound(String stackId) {
        return new IllegalStateException("Stack '%s' was not found. Check the stack ID and that the API key can see its space".formatted(stackId));
    }
}
