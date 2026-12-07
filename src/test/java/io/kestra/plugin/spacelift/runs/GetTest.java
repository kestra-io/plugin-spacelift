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

import java.time.Instant;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class GetTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Get.GetBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .runId(Property.ofValue("R1"));
    }

    @Test
    void mapsTheRunFields(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", """
            {"data":{"stack":{"run":{"id":"R1","state":"UNCONFIRMED","type":"TRACKED","title":"Add a bucket","branch":"main","commit":{"hash":"abc"},
              "createdAt":1700000000,"triggeredBy":"jane","finished":false,"canRetry":false,"needsApproval":true,"isMostRecent":true,"driftDetection":false,
              "delta":{"addCount":2,"changeCount":1,"deleteCount":0}}}}}""");

        var output = builder(wm).build().run(runContextFactory.of());

        assertThat(output.getState(), is("UNCONFIRMED"));
        assertThat(output.getCommit(), is("abc"));
        assertThat(output.getCreatedAt(), is(Instant.ofEpochSecond(1700000000)));
        assertThat(output.getTriggeredBy(), is("jane"));
        assertThat(output.getNeedsApproval(), is(true));
        assertThat(output.getIsMostRecent(), is(true));
        assertThat(output.getAddCount(), is(2));
        assertThat(output.getDeleteCount(), is(0));
        assertThat(output.getUrl(), is("%s/stack/infra-prod/run/R1".formatted(wm.getHttpBaseUrl())));
    }

    @Test
    void failsWhenTheRunDoesNotExist(WireMockRuntimeInfo wm) {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", """
            {"data":{"stack":{"run":null}}}""");

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("Run 'R1' was not found on stack 'infra-prod'"));
    }
}
