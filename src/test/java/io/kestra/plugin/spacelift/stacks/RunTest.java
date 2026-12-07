package io.kestra.plugin.spacelift.stacks;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTaskException;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import io.kestra.plugin.spacelift.runs.RunOutcome;
import io.kestra.plugin.spacelift.runs.RunType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class RunTest {
    private static final String TRIGGERED = """
        {"data":{"runTrigger":{"id":"01RUN"}}}""";

    @Inject
    private RunContextFactory runContextFactory;

    private Run.RunBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Run.builder()
            .id(IdUtils.create())
            .type(Run.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .fetchLogs(Property.ofValue(false))
            .pollFrequency(Property.ofValue(Duration.ofSeconds(1)));
    }

    private static String state(String state, boolean autodeploy) {
        return """
            {"data":{"stack":{"autodeploy":%s,"run":{"id":"01RUN","state":"%s","finished":%s}}}}""".formatted(autodeploy, state, List.of("FINISHED", "FAILED", "DISCARDED", "CANCELED", "STOPPED", "SKIPPED").contains(state));
    }

    @Test
    void startsATrackedRunWithoutWaiting(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);

        var output = builder(wm).build().run(runContextFactory.of());

        assertThat(output.getRunId(), is("01RUN"));
        assertThat(output.getState(), is(nullValue()));
        assertThat(output.finalState(), is(Optional.empty()));
        var variables = SpaceliftWireMock.lastRequest("runTrigger").path("variables");
        assertThat(variables.path("stack").asText(), is("infra-prod"));
        assertThat(variables.path("type").asText(), is("TRACKED"));
        assertThat(variables.has("sha"), is(false));
    }

    @Test
    void startsAProposedRunOnACommit(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);

        builder(wm).runType(Property.ofValue(RunType.PROPOSED)).commitSha(Property.ofExpression("{{ sha }}")).build()
            .run(runContextFactory.of(Map.of("sha", "4f2a9c1")));

        var variables = SpaceliftWireMock.lastRequest("runTrigger").path("variables");
        assertThat(variables.path("type").asText(), is("PROPOSED"));
        assertThat(variables.path("sha").asText(), is("4f2a9c1"));
    }

    @Test
    void returnsOnUnconfirmedWhenTheStackDoesNotAutodeploy(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubSequence("query RunState", "unconfirmed", state("QUEUED", false), state("PLANNING", false), state("UNCONFIRMED", false));

        var output = builder(wm).wait(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(output.getState(), is("UNCONFIRMED"));
        assertThat(output.finalState(), is(Optional.empty()));
        assertThat(SpaceliftWireMock.requests("query RunState").size(), is(3));
    }

    @Test
    void keepsWaitingPastUnconfirmedWhenTheStackAutodeploys(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubSequence("query RunState", "autodeploy", state("UNCONFIRMED", true), state("APPLYING", true), state("FINISHED", true));

        var output = builder(wm).wait(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(output.getState(), is("FINISHED"));
        assertThat(SpaceliftWireMock.requests("query RunState").size(), is(3));
    }

    @Test
    void returnsTheOutputsOfAFailedRunAndFailsTheTask(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubSequence("query RunState", "failed", state("PLANNING", false), state("FAILED", false));
        SpaceliftWireMock.stubRunLog("FAILED", "Error: module not found\\n");
        var runContext = runContextFactory.of();

        var output = builder(wm).wait(Property.ofValue(true)).fetchLogs(Property.ofValue(true)).build().run(runContext);

        assertThat(output.getRunId(), is("01RUN"));
        assertThat(output.getState(), is("FAILED"));
        assertThat(output.finalState(), is(Optional.of(State.Type.FAILED)));
        try (var in = runContext.storage().getFile(output.getLogsUri())) {
            assertThat(new String(in.readAllBytes()), is("=== PLANNING ===\nError: module not found\n"));
        }
    }

    @Test
    void endsAsAWarningWhenTheRunWasDiscarded(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("query RunState", state("DISCARDED", false));

        var output = builder(wm).wait(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(output.finalState(), is(Optional.of(State.Type.WARNING)));
    }

    @Test
    void killCancelsARunWhoseStateIsUnknown(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("runCancel", """
            {"data":{"runCancel":{"id":"01RUN"}}}""");
        var task = builder(wm).build();
        task.run(runContextFactory.of());

        task.kill();
        task.kill();

        var cancels = SpaceliftWireMock.awaitRequests("runCancel", 1);
        assertThat(cancels.size(), is(1));
        assertThat(cancels.getFirst().path("variables").path("run").asText(), is("01RUN"));
        assertThat(SpaceliftWireMock.requests("runDiscard").size(), is(0));
        assertThat(SpaceliftWireMock.requests("runStop").size(), is(0));
    }

    @Test
    void killFallsBackFromCancelToDiscardToStop(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("runCancel", """
            {"errors":[{"message":"run already started"}],"data":null}""");
        SpaceliftWireMock.stubOperation("runDiscard", """
            {"errors":[{"message":"run is not discardable"}],"data":null}""");
        SpaceliftWireMock.stubOperation("runStop", """
            {"data":{"runStop":{"id":"01RUN"}}}""");
        var task = builder(wm).build();
        task.run(runContextFactory.of());

        task.kill();

        assertThat(SpaceliftWireMock.awaitRequests("runStop", 1).size(), is(1));
        assertThat(SpaceliftWireMock.requests("runCancel").size(), is(1));
        assertThat(SpaceliftWireMock.requests("runDiscard").size(), is(1));
    }

    @Test
    void killCancelsAQueuedRunAndEndsTheWait(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("query RunState", state("QUEUED", false));
        SpaceliftWireMock.stubOperation("runCancel", """
            {"data":{"runCancel":{"id":"01RUN"}}}""");
        var task = builder(wm).wait(Property.ofValue(true)).build();
        var running = CompletableFuture.supplyAsync(() -> {
            try {
                return task.run(runContextFactory.of());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        SpaceliftWireMock.awaitRequests("query RunState", 2);

        task.kill();

        assertThat(running.get(5, TimeUnit.SECONDS).getState(), is("QUEUED"));
        assertThat(SpaceliftWireMock.awaitRequests("runCancel", 1).size(), is(1));
        assertThat(SpaceliftWireMock.requests("runDiscard").size(), is(0));
        assertThat(SpaceliftWireMock.requests("runStop").size(), is(0));
    }

    @Test
    void killDiscardsARunWaitingForConfirmation(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("query RunState", state("UNCONFIRMED", true));
        SpaceliftWireMock.stubOperation("runDiscard", """
            {"data":{"runDiscard":{"id":"01RUN"}}}""");
        var task = builder(wm).wait(Property.ofValue(true)).build();
        var running = CompletableFuture.runAsync(() -> {
            try {
                task.run(runContextFactory.of());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        SpaceliftWireMock.awaitRequests("query RunState", 2);

        task.kill();
        running.get(5, TimeUnit.SECONDS);

        assertThat(SpaceliftWireMock.awaitRequests("runDiscard", 1).size(), is(1));
        assertThat(SpaceliftWireMock.requests("runCancel").size(), is(0));
    }

    @Test
    void killNeverThrowsWhenSpaceliftIsUnreachable(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("runCancel")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("runDiscard")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("runStop")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        var task = builder(wm).build();
        task.run(runContextFactory.of());

        task.kill();

        assertThat(SpaceliftWireMock.awaitRequests("runStop", 1).size() >= 1, is(true));
    }

    @Test
    void killBeforeTheRunStartedSendsNothing(WireMockRuntimeInfo wm) {
        builder(wm).build().kill();

        assertThat(findAll(postRequestedFor(urlEqualTo("/graphql"))).size(), is(0));
    }

    @Test
    void toleratesATransientFailureWhileWaiting(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        stubFor(post(urlEqualTo("/graphql")).inScenario("blip")
            .whenScenarioStateIs(Scenario.STARTED)
            .withRequestBody(containing("query RunState"))
            .willReturn(aResponse().withStatus(502))
            .willSetStateTo("recovered"));
        stubFor(post(urlEqualTo("/graphql")).inScenario("blip")
            .whenScenarioStateIs("recovered")
            .withRequestBody(containing("query RunState"))
            .willReturn(okJson(state("FINISHED", false))));

        var output = builder(wm).wait(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(output.getState(), is("FINISHED"));
    }

    @Test
    void failsWhenSpaceliftKeepsFailingWhileWaiting(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("query RunState")).willReturn(aResponse().withStatus(502)));

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).wait(Property.ofValue(true)).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("HTTP 502"));
        assertThat(SpaceliftWireMock.requests("query RunState").size(), is(6));
    }

    @Test
    void rejectsAPollFrequencyUnderOneSecond(WireMockRuntimeInfo wm) {
        var error = assertThrows(IllegalArgumentException.class,
            () -> builder(wm).wait(Property.ofValue(true)).pollFrequency(Property.ofValue(Duration.ofMillis(100))).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("at least 1 second"));
    }

    @Test
    void failsAfterMaxDurationAndLeavesTheRunRunning(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("query RunState", state("PLANNING", false));

        var error = assertThrows(RunnableTaskException.class,
            () -> builder(wm).wait(Property.ofValue(true)).maxDuration(Property.ofValue(Duration.ofMillis(500))).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("Run 01RUN is still PLANNING after PT0.5S"));
        var output = (RunOutcome) error.getOutput();
        assertThat(output.getRunId(), is("01RUN"));
        assertThat(output.getState(), is("PLANNING"));
        assertThat(error.getMessage(), containsString("/stack/infra-prod/run/01RUN"));
        assertThat(SpaceliftWireMock.requests("runCancel").isEmpty(), is(true));
        assertThat(SpaceliftWireMock.requests("runStop").isEmpty(), is(true));
    }

    @Test
    void doesNotStartARunWhenTheTaskWasAlreadyKilled(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        var task = builder(wm).build();

        task.kill();
        var output = task.run(runContextFactory.of());

        assertThat(output.getRunId(), is(nullValue()));
        assertThat(SpaceliftWireMock.requests("runTrigger").isEmpty(), is(true));
    }

    @Test
    void returnsTheRunResultWhenTheLogsCannotBeFetched(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("query RunState", state("FAILED", false));
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("query RunDetails")).willReturn(aResponse().withStatus(502)));

        var output = builder(wm).wait(Property.ofValue(true)).fetchLogs(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(output.getState(), is("FAILED"));
        assertThat(output.getLogsUri(), is(nullValue()));
    }

    @Test
    void doesNotDiscardAnUnconfirmedRunWhenKilledDuringTheLogFetch(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runTrigger", TRIGGERED);
        SpaceliftWireMock.stubOperation("query RunState", state("UNCONFIRMED", false));
        SpaceliftWireMock.stubOperation("runDiscard", """
            {"data":{"runDiscard":{"id":"01RUN","state":"DISCARDED"}}}""");
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("query RunDetails"))
            .willReturn(okJson("""
                {"data":{"stack":{"run":{"state":"UNCONFIRMED","history":[]}}}}""").withFixedDelay(1500)));
        var task = builder(wm).wait(Property.ofValue(true)).fetchLogs(Property.ofValue(true)).build();
        var running = CompletableFuture.supplyAsync(() -> {
            try {
                return task.run(runContextFactory.of());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        SpaceliftWireMock.awaitRequests("query RunDetails", 1);

        task.kill();

        assertThat(running.get(10, TimeUnit.SECONDS).getState(), is("UNCONFIRMED"));
        assertThat(SpaceliftWireMock.requests("runDiscard").isEmpty(), is(true));
    }
}
