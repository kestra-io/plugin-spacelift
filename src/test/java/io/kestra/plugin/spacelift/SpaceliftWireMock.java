package io.kestra.plugin.spacelift;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.kestra.core.serializers.JacksonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

public final class SpaceliftWireMock {
    public static final String JWT = "test-jwt";

    private SpaceliftWireMock() {
    }

    public static void stubSession() {
        stubFor(post(urlEqualTo("/graphql"))
            .withRequestBody(containing("apiKeyUser"))
            .willReturn(okJson(session(Instant.now().plusSeconds(3600)))));
    }

    public static String session(Instant validUntil) {
        return """
            {"data":{"apiKeyUser":{"jwt":"%s","validUntil":%d}}}""".formatted(JWT, validUntil.getEpochSecond());
    }

    public static void stubOperation(String marker, String json) {
        stubFor(post(urlEqualTo("/graphql"))
            .withHeader("Authorization", equalTo("Bearer %s".formatted(JWT)))
            .withRequestBody(containing(marker))
            .willReturn(okJson(json)));
    }

    public static void stubSequence(String marker, String scenario, String... jsons) {
        for (var i = 0; i < jsons.length; i++) {
            var state = i == 0 ? Scenario.STARTED : "step-%d".formatted(i);
            var builder = post(urlEqualTo("/graphql"))
                .inScenario(scenario)
                .whenScenarioStateIs(state)
                .withHeader("Authorization", equalTo("Bearer %s".formatted(JWT)))
                .withRequestBody(containing(marker))
                .willReturn(okJson(jsons[i]));
            stubFor(i < jsons.length - 1 ? builder.willSetStateTo("step-%d".formatted(i + 1)) : builder);
        }
    }

    public static List<JsonNode> requests(String marker) throws Exception {
        var result = new ArrayList<JsonNode>();
        for (var request : findAll(postRequestedFor(urlEqualTo("/graphql")).withRequestBody(containing(marker)))) {
            result.add(JacksonMapper.ofJson().readTree(request.getBodyAsString()));
        }
        return result;
    }

    // Cancels run on their own thread, so tests wait for the expected number of requests.
    public static List<JsonNode> awaitRequests(String marker, int count) throws Exception {
        for (var i = 0; i < 250; i++) {
            var found = requests(marker);
            if (found.size() >= count) {
                return found;
            }
            Thread.sleep(20);
        }
        return requests(marker);
    }

    public static JsonNode lastRequest(String marker) throws Exception {
        return requests(marker).getLast();
    }

    // A run with one PLANNING phase that has logs and a final phase that has none, as Spacelift lists them, newest first.
    public static void stubRunLog(String runState, String line) {
        stubOperation("query RunDetails", """
            {"data":{"stack":{"run":{"id":"01RUN","state":"%s","history":[
              {"state":"%s","hasLogs":false,"stateVersion":2,"terminal":true},
              {"state":"PLANNING","hasLogs":true,"stateVersion":1,"terminal":false}]}}}}""".formatted(runState, runState));
        stubOperation("query RunLogs", logsPage(false, null, line));
    }

    public static String logsPage(boolean hasMore, String nextToken, String... messages) {
        var json = new ArrayList<String>();
        for (var message : messages) {
            json.add("""
                {"message":"%s","timestamp":1700000000}""".formatted(message));
        }
        return """
            {"data":{"stack":{"run":{"logs":{"expired":false,"deleted":false,"hasMore":%s,"nextToken":%s,"messages":[%s]}}}}}"""
            .formatted(hasMore, nextToken == null ? "null" : "\"%s\"".formatted(nextToken), String.join(",", json));
    }
}
