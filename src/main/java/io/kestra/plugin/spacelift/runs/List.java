package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.common.FetchOutput;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.FileSerde;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.spacelift.AbstractStackTask;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List the runs of a Spacelift stack",
    description = """
        Lists the tracked or proposed runs of a stack, newest first. Pages are followed until the end or until `limit` is reached. \
        `states` filters the runs after they are read, so a long history is still paged through."""
)
@Plugin(
    examples = {
        @Example(
            title = "Find the failed tracked runs among the latest ones",
            full = true,
            code = """
                id: spacelift_failed_runs
                namespace: company.team

                tasks:
                  - id: failed_runs
                    type: io.kestra.plugin.spacelift.runs.List
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    stackId: infra-prod
                    states:
                      - FAILED
                    limit: 10
                    fetchType: FETCH

                  - id: log_count
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.failed_runs.size }} failed runs"
                """
        )
    }
)
public class List extends AbstractStackTask implements RunnableTask<FetchOutput> {
    private static final String QUERY = "query RunList($stack: ID!, $before: ID) { stack(id: $stack) { %s(before: $before) { %s } } }";

    @Schema(title = "Run type", description = "`TRACKED` lists the runs that can deploy, `PROPOSED` the runs that only preview changes. Defaults to `TRACKED`.")
    @Builder.Default
    @PluginProperty(group = "main")
    private Property<RunType> runType = Property.ofValue(RunType.TRACKED);

    @Schema(title = "Run states", description = "Only return runs in one of these states. Without it, runs in every state are returned.")
    @PluginProperty(group = "processing")
    private Property<java.util.List<RunState>> states;

    @Schema(title = "Limit", description = "Maximum number of runs to return. All matching runs are returned when unset, so use `fetchType: STORE` on stacks with a long history.")
    @PluginProperty(group = "processing")
    private Property<@Min(1) Integer> limit;

    @Schema(
        title = "Fetch type",
        description = """
            `FETCH` returns the runs in `rows`, `FETCH_ONE` returns the first one in `row`, \
            `STORE` writes them to a file in internal storage and returns its `uri`. \
            `NONE` only counts them."""
    )
    @Builder.Default
    @PluginProperty(group = "destination")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public FetchOutput run(RunContext runContext) throws Exception {
        var rStackId = renderStackId(runContext);
        var rRunType = runContext.render(runType).as(RunType.class).orElse(RunType.TRACKED);
        var rStates = runContext.render(states).asList(RunState.class);
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        var rLimit = runContext.render(limit).as(Integer.class).orElse(0);
        var maxRows = rFetchType == FetchType.FETCH_ONE ? 1 : rLimit;
        var field = rRunType == RunType.PROPOSED ? "proposedRuns" : "runs";
        var query = QUERY.formatted(field, RunSummary.FIELDS);

        var rows = new ArrayList<Object>();
        Map<String, Object> firstRow = null;
        var storedFile = rFetchType == FetchType.STORE ? runContext.workingDir().createTempFile(".ion").toFile() : null;
        var size = 0L;

        try (var client = client(runContext);
             var output = storedFile == null ? null : new BufferedOutputStream(new FileOutputStream(storedFile))) {
            String cursor = null;
            do {
                var variables = new HashMap<String, Object>();
                variables.put("stack", rStackId);
                variables.put("before", cursor);

                var stack = client.query(query, variables).path("stack");
                if (stack.isMissingNode() || stack.isNull()) {
                    throw notFound(rStackId);
                }
                var page = stack.path(field);

                String lastId = null;
                for (var node : page) {
                    lastId = node.path("id").asText(null);
                    var isWanted = rStates.isEmpty() || RunState.of(node.path("state").asText(null)).filter(rStates::contains).isPresent();
                    if (!isWanted) {
                        continue;
                    }

                    var row = JacksonMapper.toMap(RunSummary.from(node, client.runUrl(rStackId, lastId)));
                    if (firstRow == null) {
                        firstRow = row;
                    }
                    switch (rFetchType) {
                        case FETCH -> rows.add(row);
                        case STORE -> FileSerde.write(Objects.requireNonNull(output), row);
                        default -> {
                        }
                    }
                    size++;
                    if (maxRows > 0 && size >= maxRows) {
                        break;
                    }
                }

                // An empty page or a repeated cursor means there is nothing older to read.
                cursor = lastId != null && !lastId.equals(cursor) ? lastId : null;
            } while (cursor != null && (maxRows == 0 || size < maxRows));
        }

        runContext.logger().info("Found {} runs on stack {}.", size, rStackId);
        var result = FetchOutput.builder().size(size);
        switch (rFetchType) {
            case FETCH -> result.rows(rows);
            case FETCH_ONE -> result.row(firstRow);
            case STORE -> result.uri(runContext.storage().putFile(storedFile));
            default -> {
            }
        }
        return result.build();
    }
}
