package io.kestra.plugin.spacelift.runs;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

@Builder
@Getter
public class RunSummary implements Output {
    static final String FIELDS = "id state type title branch commit { hash } createdAt triggeredBy finished canRetry needsApproval isMostRecent driftDetection delta { addCount changeCount deleteCount }";

    @Schema(title = "Run ID", description = "ID of the run.")
    private final String id;

    @Schema(title = "Run state", description = "State of the run, for example `FINISHED`, `FAILED` or `UNCONFIRMED`.")
    private final String state;

    @Schema(title = "Run type", description = "Type of the run, for example `TRACKED` or `PROPOSED`.")
    private final String type;

    @Schema(title = "Title", description = "Title of the run, usually the commit message.")
    private final String title;

    @Schema(title = "Branch", description = "Branch the run used.")
    private final String branch;

    @Schema(title = "Commit", description = "Hash of the commit the run used.")
    private final String commit;

    @Schema(title = "Created at", description = "When the run was created.")
    private final Instant createdAt;

    @Schema(title = "Triggered by", description = "User or system that started the run. Empty for a run started by a Git commit.")
    private final String triggeredBy;

    @Schema(title = "Finished", description = "Whether the run reached a final state.")
    private final Boolean finished;

    @Schema(title = "Can retry", description = "Whether the run can be retried with the `Retry` task.")
    private final Boolean canRetry;

    @Schema(title = "Needs approval", description = "Whether the run needs an approval before it can proceed.")
    private final Boolean needsApproval;

    @Schema(title = "Most recent", description = "Whether this is the most recent run of the stack.")
    private final Boolean isMostRecent;

    @Schema(title = "Drift detection", description = "Whether the run was started by drift detection.")
    private final Boolean driftDetection;

    @Schema(title = "Added resources", description = "Number of resources the run adds. Absent until the run is planned.")
    private final Integer addCount;

    @Schema(title = "Changed resources", description = "Number of resources the run changes. Absent until the run is planned.")
    private final Integer changeCount;

    @Schema(title = "Deleted resources", description = "Number of resources the run deletes. Absent until the run is planned.")
    private final Integer deleteCount;

    @Schema(title = "URL", description = "Link to the run in Spacelift.")
    private final String url;

    static RunSummary from(JsonNode run, String url) {
        var delta = run.path("delta");
        return RunSummary.builder()
            .id(run.path("id").asText(null))
            .state(run.path("state").asText(null))
            .type(run.path("type").asText(null))
            .title(run.path("title").asText(null))
            .branch(run.path("branch").asText(null))
            .commit(run.path("commit").path("hash").asText(null))
            .createdAt(run.hasNonNull("createdAt") ? Instant.ofEpochSecond(run.get("createdAt").asLong()) : null)
            .triggeredBy(run.path("triggeredBy").asText(null))
            .finished(flag(run, "finished"))
            .canRetry(flag(run, "canRetry"))
            .needsApproval(flag(run, "needsApproval"))
            .isMostRecent(flag(run, "isMostRecent"))
            .driftDetection(flag(run, "driftDetection"))
            .addCount(count(delta, "addCount"))
            .changeCount(count(delta, "changeCount"))
            .deleteCount(count(delta, "deleteCount"))
            .url(url)
            .build();
    }

    static Boolean flag(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asBoolean() : null;
    }

    static Integer count(JsonNode delta, String field) {
        return delta.hasNonNull(field) ? delta.get(field).asInt() : null;
    }
}
