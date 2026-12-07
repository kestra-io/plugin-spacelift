package io.kestra.plugin.spacelift.runs;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.kestra.plugin.spacelift.SpaceliftClient;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractRunTask extends AbstractStackTask {
    private static final String RUN_QUERY = "query RunDetails($stack: ID!, $run: ID!) { stack(id: $stack) { run(id: $run) { %s } } }";

    @Schema(title = "Run ID", description = "ID of the run, as shown in the run URL.")
    @NotNull
    @PluginProperty(group = "main")
    protected Property<String> runId;

    protected String renderRunId(RunContext runContext) throws IllegalVariableEvaluationException {
        return runContext.render(runId).as(String.class)
            .filter(StringUtils::isNotBlank)
            .orElseThrow(() -> new IllegalArgumentException("runId is required, copy it from the run URL in Spacelift"));
    }

    static JsonNode readRun(SpaceliftClient client, String stackId, String runId, String fields) throws Exception {
        var stack = client.query(RUN_QUERY.formatted(fields), Map.of("stack", stackId, "run", runId)).path("stack");
        if (stack.isMissingNode() || stack.isNull()) {
            throw notFound(stackId);
        }
        var run = stack.path("run");
        if (run.isMissingNode() || run.isNull()) {
            throw new IllegalStateException("Run '%s' was not found on stack '%s'. Check the run ID and that the run was not deleted".formatted(runId, stackId));
        }
        return run;
    }
}
