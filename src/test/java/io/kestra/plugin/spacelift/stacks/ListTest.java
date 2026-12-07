package io.kestra.plugin.spacelift.stacks;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.FileSerde;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

@KestraTest
@WireMockTest
class ListTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static String page(String cursor, boolean hasNext, String... ids) {
        var edges = new ArrayList<String>();
        for (var id : ids) {
            edges.add("""
                {"node":{"id":"%s","name":"Stack %s","state":"FINISHED","repository":"infrastructure","branch":"main","projectRoot":null,
                "labels":["production"],"space":"root","trackedCommit":{"hash":"abc"},"isDrifted":false,"blocker":null}}""".formatted(id, id));
        }
        return """
            {"data":{"searchStacks":{"edges":[%s],"pageInfo":{"endCursor":"%s","hasNextPage":%s}}}}""".formatted(String.join(",", edges), cursor, hasNext);
    }

    private io.kestra.plugin.spacelift.stacks.List.ListBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return io.kestra.plugin.spacelift.stacks.List.builder()
            .id(IdUtils.create())
            .type(io.kestra.plugin.spacelift.stacks.List.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"));
    }

    @Test
    void followsThePagesUntilTheEnd(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        stubFor(post(urlEqualTo("/graphql")).atPriority(1)
            .withRequestBody(containing("searchStacks"))
            .withRequestBody(matchingJsonPath("$.variables.input.after", equalTo("cursor-1")))
            .willReturn(okJson(page("cursor-2", false, "s3"))));
        stubFor(post(urlEqualTo("/graphql")).atPriority(2)
            .withRequestBody(containing("searchStacks"))
            .willReturn(okJson(page("cursor-1", true, "s1", "s2"))));

        var output = builder(wm).build().run(runContextFactory.of());

        assertThat(output.getSize(), is(3L));
        assertThat(output.getRows().size(), is(3));
        assertThat(((Map<?, ?>) output.getRows().getLast()).get("id"), is("s3"));
        assertThat(SpaceliftWireMock.requests("searchStacks").size(), is(2));
    }

    @Test
    void stopsAtTheLimit(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("searchStacks", page("cursor-1", true, "s1", "s2"));

        var output = builder(wm).limit(Property.ofValue(2)).build().run(runContextFactory.of());

        assertThat(output.getSize(), is(2L));
        assertThat(SpaceliftWireMock.requests("searchStacks").size(), is(1));
        assertThat(SpaceliftWireMock.lastRequest("searchStacks").path("variables").path("input").path("first").asInt(), is(2));
    }

    @Test
    void mapsFiltersToServerSidePredicates(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("searchStacks", page("c", false));

        builder(wm).filters(StackFilters.builder()
            .repository(Property.ofValue(List.of("my-org/infrastructure", "my-org/platform")))
            .labels(Property.ofValue(List.of("production")))
            .state(Property.ofValue(List.of(StackState.FAILED, StackState.UNCONFIRMED)))
            .vendor(Property.ofValue(List.of(Vendor.OPENTOFU)))
            .locked(Property.ofValue(false))
            .space(Property.ofValue(List.of("root")))
            .drifted(Property.ofValue(true))
            .search(Property.ofValue("network"))
            .predicates(Property.ofValue(List.of(Map.of("field", "autodeploy", "constraint", Map.of("booleanEquals", List.of(true))))))
            .build()).build().run(runContextFactory.of());

        var input = SpaceliftWireMock.lastRequest("searchStacks").path("variables").path("input");
        assertThat(input.path("fullTextSearch").asText(), is("network"));
        var predicates = input.path("predicates");
        assertThat(predicates.size(), is(8));
        assertThat(predicates.path(0), is(JacksonMapper.ofJson().readTree("{\"field\":\"repository\",\"constraint\":{\"stringMatches\":[\"my-org/infrastructure\",\"my-org/platform\"]}}")));
        assertThat(predicates.get(1), is(JacksonMapper.ofJson().readTree("{\"field\":\"label\",\"constraint\":{\"stringMatches\":[\"production\"]}}")));
        assertThat(predicates.get(2), is(JacksonMapper.ofJson().readTree("{\"field\":\"space\",\"constraint\":{\"hierarchyNodeValueEquals\":[\"root\"]}}")));
        assertThat(predicates.get(3), is(JacksonMapper.ofJson().readTree("{\"field\":\"state\",\"constraint\":{\"enumEquals\":[\"FAILED\",\"UNCONFIRMED\"]}}")));
        assertThat(predicates.get(4), is(JacksonMapper.ofJson().readTree("{\"field\":\"vendor\",\"constraint\":{\"enumEquals\":[\"OpenTofu\"]}}")));
        assertThat(predicates.get(5), is(JacksonMapper.ofJson().readTree("{\"field\":\"locked\",\"constraint\":{\"booleanEquals\":[false]}}")));
        assertThat(predicates.get(6), is(JacksonMapper.ofJson().readTree("{\"field\":\"drifted\",\"constraint\":{\"booleanEquals\":[true]}}")));
        assertThat(predicates.get(7), is(JacksonMapper.ofJson().readTree("{\"field\":\"autodeploy\",\"constraint\":{\"booleanEquals\":[true]}}")));
    }

    @Test
    void sendsNoPredicateWithoutFilters(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("searchStacks", page("c", false, "s1"));

        builder(wm).build().run(runContextFactory.of());

        var input = SpaceliftWireMock.lastRequest("searchStacks").path("variables").path("input");
        assertThat(input.has("predicates"), is(false));
        assertThat(input.has("after"), is(false));
    }

    @Test
    void fetchesOneRow(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("searchStacks", page("cursor-1", true, "s1", "s2"));

        var output = builder(wm).fetchType(Property.ofValue(FetchType.FETCH_ONE)).build().run(runContextFactory.of());

        assertThat(output.getRow().get("id"), is("s1"));
        assertThat(output.getRows(), is(nullValue()));
        assertThat(SpaceliftWireMock.lastRequest("searchStacks").path("variables").path("input").path("first").asInt(), is(1));
    }

    @Test
    void storesTheRowsInInternalStorage(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("searchStacks", page("c", false, "s1", "s2"));
        var runContext = runContextFactory.of();

        var output = builder(wm).fetchType(Property.ofValue(FetchType.STORE)).build().run(runContext);

        var stored = new ArrayList<Object>();
        try (var in = runContext.storage().getFile(output.getUri())) {
            FileSerde.read(in, stored::add);
        }
        assertThat(output.getSize(), is(2L));
        assertThat(stored.size(), is(2));
        assertThat(((Map<?, ?>) stored.getFirst()).get("name"), is("Stack s1"));
    }
}
