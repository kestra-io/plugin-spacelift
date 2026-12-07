package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

@Builder
@Getter
public class RunDecision implements Output {
    @Schema(title = "Run ID", description = "ID of the Spacelift run.")
    private final String runId;

    @Schema(title = "Run state", description = "State of the run as reported by Spacelift right after the decision.")
    private final String state;
}
