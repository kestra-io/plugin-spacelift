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
class DiscardTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Discard.DiscardBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Discard.builder()
            .id(IdUtils.create())
            .type(Discard.class.getName())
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
    void discardsARunWaitingForConfirmationWithTheNote(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", run("UNCONFIRMED"));
        SpaceliftWireMock.stubOperation("runDiscard", """
            {"data":{"runDiscard":{"id":"R1","state":"DISCARDED"}}}""");

        var output = builder(wm).note(Property.ofValue("Plan deletes resources")).build().run(runContextFactory.of());

        assertThat(output.getState(), is("DISCARDED"));
        assertThat(SpaceliftWireMock.lastRequest("runDiscard").path("variables").path("note").asText(), is("Plan deletes resources"));
    }

    @Test
    void refusesARunThatAlreadyStartedApplying(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", run("APPLYING"));

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("is APPLYING and can no longer be discarded"));
        assertThat(SpaceliftWireMock.requests("runDiscard").isEmpty(), is(true));
    }
}
