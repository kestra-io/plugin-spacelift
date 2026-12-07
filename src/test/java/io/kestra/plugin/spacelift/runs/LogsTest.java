package io.kestra.plugin.spacelift.runs;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;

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
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class LogsTest {
    private static final String HISTORY = """
        {"data":{"stack":{"run":{"id":"R1","state":"FINISHED","history":[
          {"state":"FINISHED","hasLogs":false,"stateVersion":4,"terminal":true},
          {"state":"APPLYING","hasLogs":true,"stateVersion":3,"terminal":false},
          {"state":"UNCONFIRMED","hasLogs":false,"stateVersion":2,"terminal":false},
          {"state":"PLANNING","hasLogs":true,"stateVersion":1,"terminal":false}]}}}}""";

    @Inject
    private RunContextFactory runContextFactory;

    private Logs.LogsBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Logs.builder()
            .id(IdUtils.create())
            .type(Logs.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"));
    }

    private static void stubLogsOfPhase(String phase, String json) {
        stubFor(post(urlEqualTo("/graphql")).atPriority(1)
            .withRequestBody(containing("query RunLogs"))
            .withRequestBody(matchingJsonPath("$.variables.state", equalTo(phase)))
            .willReturn(okJson(json)));
    }

    private static String read(RunContext runContext, URI uri) throws Exception {
        try (var in = runContext.storage().getFile(uri)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void writesThePhasesOfTheLatestRunOldestFirst(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query LatestRun", """
            {"data":{"stack":{"runs":[{"id":"T1","type":"TASK"},{"id":"R1","type":"TRACKED"},{"id":"R0","type":"TRACKED"}]}}}""");
        SpaceliftWireMock.stubOperation("query RunDetails", HISTORY);
        stubLogsOfPhase("PLANNING", SpaceliftWireMock.logsPage(false, null, "Planning started\\nNo changes\\n"));
        stubLogsOfPhase("APPLYING", SpaceliftWireMock.logsPage(false, null, "Applied"));
        var runContext = runContextFactory.of();

        var output = builder(wm).build().run(runContext);

        assertThat(output.getRunId(), is("R1"));
        assertThat(output.getState(), is("FINISHED"));
        assertThat(output.getPhases(), is(List.of("PLANNING", "APPLYING")));
        assertThat(output.getLineCount(), is(3L));
        assertThat(read(runContext, output.getUri()), is("=== PLANNING ===\nPlanning started\nNo changes\n=== APPLYING ===\nApplied\n"));
        assertThat(SpaceliftWireMock.lastRequest("query RunLogs").path("variables").path("version").asInt(), is(3));
        assertThat(SpaceliftWireMock.lastRequest("query RunLogs").path("query").asText(), containsString("sanitize: true"));
    }

    @Test
    void keepsOnlyTheRequestedPhases(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", HISTORY);
        SpaceliftWireMock.stubOperation("query RunLogs", SpaceliftWireMock.logsPage(false, null, "Applied"));
        var runContext = runContextFactory.of();

        var output = builder(wm).runId(Property.ofValue("R1")).phases(Property.ofValue(List.of(RunState.APPLYING))).build().run(runContext);

        assertThat(output.getPhases(), is(List.of("APPLYING")));
        assertThat(SpaceliftWireMock.requests("query RunLogs").size(), is(1));
        assertThat(SpaceliftWireMock.requests("query LatestRun").size(), is(0));
    }

    @Test
    void followsTheTokenUntilTheLastPage(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", HISTORY);
        stubFor(post(urlEqualTo("/graphql")).atPriority(1)
            .withRequestBody(containing("query RunLogs"))
            .withRequestBody(matchingJsonPath("$.variables.token", equalTo("compacted-2")))
            .willReturn(okJson(SpaceliftWireMock.logsPage(false, null, "second page"))));
        stubFor(post(urlEqualTo("/graphql")).atPriority(2)
            .withRequestBody(containing("query RunLogs"))
            .willReturn(okJson(SpaceliftWireMock.logsPage(true, "compacted-2", "first page"))));
        var runContext = runContextFactory.of();

        var output = builder(wm).runId(Property.ofValue("R1")).phases(Property.ofValue(List.of(RunState.PLANNING))).build().run(runContext);

        assertThat(read(runContext, output.getUri()), is("=== PLANNING ===\nfirst page\nsecond page\n"));
        assertThat(SpaceliftWireMock.requests("query RunLogs").size(), is(2));
    }

    @Test
    void stopsWhenSpaceliftRepeatsTheToken(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", HISTORY);
        SpaceliftWireMock.stubOperation("query RunLogs", SpaceliftWireMock.logsPage(true, "same-token", "line"));

        var output = builder(wm).runId(Property.ofValue("R1")).phases(Property.ofValue(List.of(RunState.PLANNING))).build().run(runContextFactory.of());

        assertThat(output.getLineCount(), is(2L));
        assertThat(SpaceliftWireMock.requests("query RunLogs").size(), is(2));
    }

    @Test
    void skipsPhasesWithExpiredOrNoLogs(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", HISTORY);
        stubLogsOfPhase("PLANNING", """
            {"data":{"stack":{"run":{"logs":null}}}}""");
        stubLogsOfPhase("APPLYING", """
            {"data":{"stack":{"run":{"logs":{"expired":true,"deleted":false,"hasMore":false,"nextToken":null,"messages":[]}}}}}""");
        var runContext = runContextFactory.of();

        var output = builder(wm).runId(Property.ofValue("R1")).build().run(runContext);

        assertThat(output.getPhases(), is(List.of()));
        assertThat(output.getLineCount(), is(0L));
        assertThat(read(runContext, output.getUri()), is(""));
    }

    @Test
    void failsWhenTheStackHasNoTrackedRun(WireMockRuntimeInfo wm) {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query LatestRun", """
            {"data":{"stack":{"runs":[{"id":"P1","type":"PROPOSED"}]}}}""");

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("has no tracked runs yet"));
    }
}
