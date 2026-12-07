package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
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
public abstract class AbstractRunDecisionTask extends AbstractRunTask implements RunnableTask<RunDecision> {
    @Schema(title = "Note", description = "Note shown in the audit trail of the run.")
    @PluginProperty(group = "processing")
    private Property<String> note;

    protected abstract String mutation();

    protected abstract String mutationField();

    protected abstract String pastTense();

    protected abstract boolean isAllowedIn(String state);

    protected abstract String refusal(String runId, String stackId, String state);

    @Override
    public RunDecision run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunId = renderRunId(runContext);
        var rNote = runContext.render(note).as(String.class).orElse(null);

        try (var client = client(runContext)) {
            var runUrl = client.runUrl(rStackId, rRunId);
            var state = readRun(client, rStackId, rRunId, "state").path("state").asText(null);
            if (!isAllowedIn(state)) {
                throw new IllegalStateException("%s Check the run in Spacelift: %s".formatted(refusal(rRunId, rStackId, state), runUrl));
            }

            var variables = new HashMap<String, Object>();
            variables.put("stack", rStackId);
            variables.put("run", rRunId);
            variables.put("note", rNote);
            var decided = client.query(mutation(), variables).path(mutationField());
            runContext.logger().info("{} run {} on stack {}. View it in Spacelift: {}", pastTense(), rRunId, rStackId, runUrl);
            return RunDecision.builder().runId(rRunId).state(decided.path("state").asText(null)).build();
        }
    }
}
