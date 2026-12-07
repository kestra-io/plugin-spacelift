package io.kestra.plugin.spacelift.runs;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class ConfirmTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Confirm.ConfirmBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Confirm.builder()
            .id(IdUtils.create())
            .type(Confirm.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .runId(Property.ofValue("R1"));
    }

    private static String run(String state) {
        return """
            {"data":{"stack":{"run":{"state":"%s"}}}}""".formatted(state);
    }

    @Test
    void confirmsAnUnconfirmedRunWithTheNote(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", run("UNCONFIRMED"));
        SpaceliftWireMock.stubOperation("runConfirm", """
            {"data":{"runConfirm":{"id":"R1","state":"CONFIRMED"}}}""");

        var output = builder(wm).note(Property.ofValue("Reviewed")).build().run(runContextFactory.of());

        assertThat(output.getRunId(), is("R1"));
        assertThat(output.getState(), is("CONFIRMED"));
        var variables = SpaceliftWireMock.lastRequest("runConfirm").path("variables");
        assertThat(variables.path("stack").asText(), is("infra-prod"));
        assertThat(variables.path("run").asText(), is("R1"));
        assertThat(variables.path("note").asText(), is("Reviewed"));
    }

    @Test
    void refusesARunInAnotherStateWithoutSendingTheMutation(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", run("APPLYING"));

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("is APPLYING, only a run in UNCONFIRMED can be confirmed"));
        assertThat(SpaceliftWireMock.requests("runConfirm").isEmpty(), is(true));
    }
}
