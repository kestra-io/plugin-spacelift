package io.kestra.plugin.spacelift.runs;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.FileSerde;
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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

@KestraTest
@WireMockTest
class ListTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static String run(String id, String state) {
        return """
            {"id":"%s","state":"%s","type":"TRACKED","title":"Deploy","branch":"main","commit":{"hash":"abc"},"createdAt":1700000000,"triggeredBy":null,
             "finished":true,"canRetry":false,"needsApproval":false,"isMostRecent":false,"driftDetection":false,"delta":null}""".formatted(id, state);
    }

    private static String page(String field, String... runs) {
        return """
            {"data":{"stack":{"%s":[%s]}}}""".formatted(field, String.join(",", runs));
    }

    private static void stubBefore(String cursor, String json) {
        stubFor(post(urlEqualTo("/graphql")).atPriority(1)
            .withRequestBody(containing("query RunList"))
            .withRequestBody(matchingJsonPath("$.variables.before", equalTo(cursor)))
            .willReturn(okJson(json)));
    }

    private static void stubFirstPage(String json) {
        stubFor(post(urlEqualTo("/graphql")).atPriority(2).withRequestBody(containing("query RunList")).willReturn(okJson(json)));
    }

    private io.kestra.plugin.spacelift.runs.List.ListBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return io.kestra.plugin.spacelift.runs.List.builder()
            .id(IdUtils.create())
            .type(io.kestra.plugin.spacelift.runs.List.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"));
    }

    @Test
    void pagesWithTheLastRunIdAndFiltersByState(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        stubFirstPage(page("runs", run("R5", "FINISHED"), run("R4", "FAILED")));
        stubBefore("R4", page("runs", run("R3", "FAILED"), run("R2", "FINISHED")));
        stubBefore("R2", page("runs"));

        var output = builder(wm).states(Property.ofValue(List.of(RunState.FAILED))).build().run(runContextFactory.of());

        assertThat(output.getSize(), is(2L));
        var first = (Map<?, ?>) output.getRows().getFirst();
        assertThat(first.get("id"), is("R4"));
        assertThat(first.get("createdAt"), is("2023-11-14T22:13:20Z"));
        assertThat(first.get("addCount"), is(nullValue()));
        assertThat(first.get("url"), is("%s/stack/infra-prod/run/R4".formatted(wm.getHttpBaseUrl())));
        assertThat(((Map<?, ?>) output.getRows().getLast()).get("id"), is("R3"));
        assertThat(SpaceliftWireMock.requests("query RunList").size(), is(3));
    }

    @Test
    void readsProposedRunsAndReturnsOnlyTheFirstForFetchOne(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        stubFirstPage(page("proposedRuns", run("R3", "FINISHED"), run("R2", "FINISHED")));

        var output = builder(wm).runType(Property.ofValue(RunType.PROPOSED)).fetchType(Property.ofValue(FetchType.FETCH_ONE)).build()
            .run(runContextFactory.of());

        assertThat(output.getSize(), is(1L));
        assertThat(((Map<?, ?>) output.getRow()).get("id"), is("R3"));
        assertThat(SpaceliftWireMock.lastRequest("query RunList").path("query").asText(), containsString("proposedRuns(before: $before)"));
        assertThat(SpaceliftWireMock.requests("query RunList").size(), is(1));
    }

    @Test
    void storesOnlyTheFirstRunsUpToTheLimit(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        stubFirstPage(page("runs", run("R3", "FINISHED"), run("R2", "FINISHED"), run("R1", "FINISHED")));
        var runContext = runContextFactory.of();

        var output = builder(wm).limit(Property.ofValue(2)).fetchType(Property.ofValue(FetchType.STORE)).build().run(runContext);

        var stored = new ArrayList<Object>();
        try (var in = runContext.storage().getFile(output.getUri())) {
            FileSerde.read(in, stored::add);
        }
        assertThat(output.getSize(), is(2L));
        assertThat(stored.size(), is(2));
        assertThat(((Map<?, ?>) stored.getLast()).get("id"), is("R2"));
    }
}
