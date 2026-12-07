package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

import java.net.URI;
import java.util.Optional;

@Builder
@Getter
public class RunOutcome implements Output {
    @Schema(title = "Run ID", description = "ID of the Spacelift run.")
    private final String runId;

    @Schema(
        title = "Run state",
        description = "State of the run when the task stopped waiting. Absent when `wait` is `false`."
    )
    private final String state;

    @Schema(
        title = "Logs URI",
        description = "URI of the run logs in internal storage. Absent when `wait` or `fetchLogs` is `false`, or when the logs could not be fetched."
    )
    private final URI logsUri;

    @Override
    public Optional<State.Type> finalState() {
        return RunState.taskState(state);
    }
}
