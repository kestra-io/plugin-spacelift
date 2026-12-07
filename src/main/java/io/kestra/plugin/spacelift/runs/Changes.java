package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.runners.RunContext;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Get the changes planned by a Spacelift run",
    description = """
        Read-only. Returns how many resources the run adds, changes, deletes, imports and moves, and the list of changed resources with their action. \
        The counts are absent until the run is planned, so a flow never reads a run that was not planned as one without deletions. \
        Spacelift does not return a resource type, read it from the address, for example `aws_s3_bucket` in `aws_s3_bucket.logs`. \
        The full plan JSON cannot be downloaded through the Spacelift API. To get it, add an `after_plan` hook to the stack that exports `terraform show -json` somewhere the flow can read."""
)
@Plugin(
    examples = {
        @Example(
            title = "Log what a run plans to delete",
            full = true,
            code = """
                id: spacelift_planned_deletions
                namespace: company.team

                tasks:
                  - id: changes
                    type: io.kestra.plugin.spacelift.runs.Changes
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    runId: 01KABCDEFGHJKMNPQRSTVWXYZ0

                  - id: log_deletions
                    type: io.kestra.plugin.core.log.Log
                    message: "The run deletes {{ outputs.changes.deleteCount }} resources"
                """
        )
    }
)
public class Changes extends AbstractRunTask implements RunnableTask<Changes.Output> {
    private static final String FIELDS = """
        delta { addCount changeCount deleteCount importCount moveCount } \
        changesV3(input: {}) { resources { address previousAddress metadata { type result moved } } }""";

    @Override
    public Output run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunId = renderRunId(runContext);

        try (var client = client(runContext)) {
            var run = readRun(client, rStackId, rRunId, FIELDS);
            var delta = run.path("delta");

            var resources = new ArrayList<Resource>();
            for (var group : run.path("changesV3")) {
                for (var resource : group.path("resources")) {
                    var metadata = resource.path("metadata");
                    resources.add(Resource.builder()
                        .address(resource.path("address").asText(null))
                        .previousAddress(StringUtils.defaultIfEmpty(resource.path("previousAddress").asText(null), null))
                        .action(ChangeType.of(metadata.path("type").asText(null)))
                        .result(metadata.path("result").asText(null))
                        .moved(RunSummary.flag(metadata, "moved"))
                        .build());
                }
            }

            runContext.logger().info("Run {} on stack {} changes {} resources. View it in Spacelift: {}", rRunId, rStackId, resources.size(), client.runUrl(rStackId, rRunId));
            return Output.builder()
                .addCount(RunSummary.count(delta, "addCount"))
                .changeCount(RunSummary.count(delta, "changeCount"))
                .deleteCount(RunSummary.count(delta, "deleteCount"))
                .importCount(RunSummary.count(delta, "importCount"))
                .moveCount(RunSummary.count(delta, "moveCount"))
                .resources(resources)
                .build();
        }
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "Added resources", description = "Number of resources the run adds. Absent until the run is planned.")
        private final Integer addCount;

        @Schema(title = "Changed resources", description = "Number of resources the run changes. Absent until the run is planned.")
        private final Integer changeCount;

        @Schema(title = "Deleted resources", description = "Number of resources the run deletes. Absent until the run is planned.")
        private final Integer deleteCount;

        @Schema(title = "Imported resources", description = "Number of resources the run imports. Absent until the run is planned.")
        private final Integer importCount;

        @Schema(title = "Moved resources", description = "Number of resources the run moves. Absent until the run is planned.")
        private final Integer moveCount;

        @Schema(title = "Resources", description = "Resources the run touches, empty until the run is planned.")
        private final List<Resource> resources;
    }

    @Builder
    @Getter
    public static class Resource {
        @Schema(title = "Address", description = "Address of the resource, for example `aws_s3_bucket.logs`. The resource type is the part before the name, for example `aws_s3_bucket`.")
        private final String address;

        @Schema(title = "Previous address", description = "Address the resource had before the run moved it. Absent when it was not moved.")
        private final String previousAddress;

        @Schema(title = "Action", description = "What the run does to the resource, for example `ADD`, `CHANGE`, `DELETE` or `NOOP`. `UNKNOWN` when Spacelift returns an action this plugin does not know.")
        private final ChangeType action;

        @Schema(title = "Result", description = "Outcome of the action, for example `PLANNED` or `SUCCESSFUL`.")
        private final String result;

        @Schema(title = "Moved", description = "Whether the resource was moved to another address.")
        private final Boolean moved;
    }
}
