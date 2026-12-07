package io.kestra.plugin.spacelift.runs;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class RetryTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Retry.RetryBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Retry.builder()
            .id(IdUtils.create())
            .type(Retry.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .runId(Property.ofValue("R1"))
            .fetchLogs(Property.ofValue(false))
            .pollFrequency(Property.ofValue(Duration.ofSeconds(1)));
    }

    private static String run(boolean canRetry) {
        return """
            {"data":{"stack":{"run":{"id":"R1","state":"FAILED","canRetry":%s}}}}""".formatted(canRetry);
    }

    @Test
    void refusesARunThatCannotBeRetried(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", run(false));

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("is FAILED and Spacelift reports that it cannot be retried"));
        assertThat(SpaceliftWireMock.requests("runRetry").isEmpty(), is(true));
    }

    @Test
    void returnsTheNewRunIdWithoutWaiting(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", run(true));
        SpaceliftWireMock.stubOperation("runRetry", """
            {"data":{"runRetry":{"id":"R2"}}}""");

        var output = builder(wm).build().run(runContextFactory.of());

        assertThat(output.getRunId(), is("R2"));
        assertThat(output.getState(), is(nullValue()));
        assertThat(SpaceliftWireMock.lastRequest("runRetry").path("variables").path("run").asText(), is("R1"));
    }

    @Test
    void waitsForTheNewRunAndStoresItsLogsWhenItFails(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("runRetry", """
            {"data":{"runRetry":{"id":"R2"}}}""");
        SpaceliftWireMock.stubOperation("query RunState", """
            {"data":{"stack":{"autodeploy":false,"run":{"id":"R2","state":"FAILED","finished":true}}}}""");
        SpaceliftWireMock.stubOperation("query RunDetails", """
            {"data":{"stack":{"run":{"id":"R1","state":"FAILED","canRetry":true,"history":[{"state":"PLANNING","hasLogs":true,"stateVersion":1,"terminal":false}]}}}}""");
        SpaceliftWireMock.stubOperation("query RunLogs", SpaceliftWireMock.logsPage(false, null, "Failed to download module\\n"));

        var output = builder(wm).wait(Property.ofValue(true)).fetchLogs(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(output.getRunId(), is("R2"));
        assertThat(output.getState(), is("FAILED"));
        assertThat(output.finalState(), is(Optional.of(State.Type.FAILED)));
        assertThat(output.getLogsUri(), is(notNullValue()));
        assertThat(SpaceliftWireMock.lastRequest("query RunLogs").path("variables").path("run").asText(), is("R2"));
    }
}
