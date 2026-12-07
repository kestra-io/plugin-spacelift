package io.kestra.plugin.spacelift.stacks;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.models.tasks.Output;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Getter;

import java.util.ArrayList;
import java.util.List;

@Builder
@Getter
public class StackSummary implements Output {
    static final String FIELDS = "id name namespace state repository branch projectRoot labels space trackedCommit { hash } isDrifted blocker { id } administrative lockedAt lockedBy";

    @Schema(title = "Stack ID", description = "ID (slug) of the stack.")
    private final String id;

    @Schema(title = "Stack name", description = "Display name of the stack.")
    private final String name;

    @Schema(title = "Administrative", description = "Whether the stack can manage other stacks and Spacelift resources.")
    private final Boolean administrative;

    @Schema(title = "Locked", description = "Whether the stack is locked, which stops other users from starting runs on it.")
    private final Boolean locked;

    @Schema(title = "Stack state", description = "State of the latest run, for example `FINISHED`, `FAILED` or `UNCONFIRMED`.")
    private final String state;

    @Schema(title = "Repository", description = "Source repository as `owner/repository`, the format the `repository` filter of the List task takes.")
    private final String repository;

    @Schema(title = "Branch", description = "Tracked branch of the repository.")
    private final String branch;

    @Schema(title = "Project root", description = "Directory of the repository the stack works in. Empty when the stack uses the repository root.")
    private final String projectRoot;

    @Schema(title = "Labels", description = "Labels attached to the stack.")
    private final List<String> labels;

    @Schema(title = "Space ID", description = "ID of the space the stack belongs to.")
    private final String space;

    @Schema(title = "Tracked commit", description = "Hash of the commit the stack is tracking.")
    private final String trackedCommit;

    @Schema(title = "Drift status", description = "Whether the stack is drifted. Absent when Spacelift does not report it.")
    private final Boolean isDrifted;

    @Schema(title = "Blocking run ID", description = "ID of the run blocking the stack queue. Absent when no run blocks it.")
    private final String blockingRunId;

    private static String repository(JsonNode stack) {
        var name = stack.path("repository").asText(null);
        var owner = stack.path("namespace").asText(null);
        return name == null || owner == null || owner.isEmpty() ? name : "%s/%s".formatted(owner, name);
    }

    static StackSummary from(JsonNode stack) {
        var labels = new ArrayList<String>();
        stack.path("labels").forEach(label -> labels.add(label.asText()));

        return StackSummary.builder()
            .id(stack.path("id").asText(null))
            .name(stack.path("name").asText(null))
            .administrative(stack.hasNonNull("administrative") ? stack.get("administrative").asBoolean() : null)
            .locked(stack.hasNonNull("lockedAt") || stack.hasNonNull("lockedBy"))
            .state(stack.path("state").asText(null))
            .repository(repository(stack))
            .branch(stack.path("branch").asText(null))
            .projectRoot(stack.path("projectRoot").asText(null))
            .labels(labels)
            .space(stack.path("space").asText(null))
            .trackedCommit(stack.path("trackedCommit").path("hash").asText(null))
            .isDrifted(stack.hasNonNull("isDrifted") ? stack.get("isDrifted").asBoolean() : null)
            .blockingRunId(stack.path("blocker").path("id").asText(null))
            .build();
    }
}
