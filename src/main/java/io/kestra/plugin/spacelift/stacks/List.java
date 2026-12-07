package io.kestra.plugin.spacelift.stacks;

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
import io.kestra.plugin.spacelift.AbstractSpaceliftTask;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "List Spacelift stacks",
    description = """
        Lists the stacks visible to the API key. Filters are applied by Spacelift: several values of one filter match any of them, \
        and different filters must all match. Pages are followed until the end or until `limit` is reached."""
)
@Plugin(
    examples = {
        @Example(
            title = "List the failed or unconfirmed production stacks of a repository",
            full = true,
            code = """
                id: spacelift_stacks_needing_attention
                namespace: company.team

                tasks:
                  - id: stacks_needing_attention
                    type: io.kestra.plugin.spacelift.stacks.List
                    endpoint: https://my-account.app.spacelift.io
                    apiKeyId: "{{ secret('SPACELIFT_API_KEY_ID') }}"
                    apiKeySecret: "{{ secret('SPACELIFT_API_KEY_SECRET') }}"
                    filters:
                      repository:
                        - my-org/infrastructure
                      state:
                        - FAILED
                        - UNCONFIRMED
                      labels:
                        - production
                    fetchType: FETCH

                  - id: log_count
                    type: io.kestra.plugin.core.log.Log
                    message: "{{ outputs.stacks_needing_attention.size }} stacks need attention"
                """
        )
    }
)
public class List extends AbstractSpaceliftTask implements RunnableTask<FetchOutput> {
    private static final int PAGE_SIZE = 50;
    private static final String QUERY = """
        query StacksPage($input: SearchInput!) {
          searchStacks(input: $input) {
            edges { node { %s } }
            pageInfo { endCursor hasNextPage }
          }
        }""".formatted(StackSummary.FIELDS);

    @Schema(title = "Filters", description = "Narrow the stacks Spacelift returns. Without filters, every visible stack is listed.")
    @PluginProperty(group = "processing")
    private StackFilters filters;

    @Schema(title = "Limit", description = "Maximum number of stacks to return. All matching stacks are returned when unset, so use `fetchType: STORE` on large accounts.")
    @PluginProperty(group = "processing")
    private Property<@Min(1) Integer> limit;

    @Schema(
        title = "Fetch type",
        description = """
            `FETCH` returns the stacks in `rows`, `FETCH_ONE` returns the first one in `row`, \
            `STORE` writes them to a file in internal storage and returns its `uri`, which suits large accounts. \
            `NONE` only counts them."""
    )
    @Builder.Default
    @PluginProperty(group = "destination")
    private Property<FetchType> fetchType = Property.ofValue(FetchType.FETCH);

    @Override
    public FetchOutput run(RunContext runContext) throws Exception {
        var rFetchType = runContext.render(fetchType).as(FetchType.class).orElse(FetchType.FETCH);
        var rLimit = runContext.render(limit).as(Integer.class).orElse(0);
        var maxRows = rFetchType == FetchType.FETCH_ONE ? 1 : rLimit;

        var rPredicates = filters == null ? new ArrayList<Map<String, Object>>() : filters.toPredicates(runContext);
        var rSearch = filters == null ? null : filters.toSearch(runContext);

        var rows = new ArrayList<Object>();
        Map<String, Object> firstRow = null;
        var storedFile = rFetchType == FetchType.STORE ? runContext.workingDir().createTempFile(".ion").toFile() : null;
        var size = 0L;

        try (var client = client(runContext);
             var output = storedFile == null ? null : new BufferedOutputStream(new FileOutputStream(storedFile))) {
            String cursor = null;
            do {
                var input = new LinkedHashMap<String, Object>();
                input.put("first", maxRows > 0 ? Math.min(PAGE_SIZE, maxRows - size) : PAGE_SIZE);
                if (cursor != null) {
                    input.put("after", cursor);
                }
                if (rSearch != null) {
                    input.put("fullTextSearch", rSearch);
                }
                if (!rPredicates.isEmpty()) {
                    input.put("predicates", rPredicates);
                }

                var page = client.query(QUERY, Map.of("input", input)).path("searchStacks");
                for (var edge : page.path("edges")) {
                    var row = JacksonMapper.toMap(StackSummary.from(edge.path("node")));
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
                }

                var next = page.path("pageInfo");
                var endCursor = next.path("endCursor").asText(null);
                cursor = next.path("hasNextPage").asBoolean(false) && endCursor != null && !endCursor.equals(cursor) ? endCursor : null;
            } while (cursor != null && (maxRows == 0 || size < maxRows));
        }

        runContext.logger().info("Found {} stacks matching the filters.", size);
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
