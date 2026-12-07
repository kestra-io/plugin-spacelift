package io.kestra.plugin.spacelift.stacks;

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
import static org.hamcrest.Matchers.is;

@KestraTest
@WireMockTest
class DeleteTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Delete.DeleteBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Delete.builder()
            .id(IdUtils.create())
            .type(Delete.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("preview-42"));
    }

    @Test
    void keepsTheResourcesByDefault(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackDelete", """
            {"data":{"stackDelete":{"id":"preview-42"}}}""");

        builder(wm).build().run(runContextFactory.of());

        var variables = SpaceliftWireMock.lastRequest("stackDelete").path("variables");
        assertThat(variables.path("id").asText(), is("preview-42"));
        assertThat(variables.path("destroyResources").asBoolean(true), is(false));
    }

    @Test
    void destroysTheResourcesWhenAsked(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackDelete", """
            {"data":{"stackDelete":{"id":"preview-42"}}}""");

        builder(wm).destroyResources(Property.ofValue(true)).build().run(runContextFactory.of());

        assertThat(SpaceliftWireMock.lastRequest("stackDelete").path("variables").path("destroyResources").asBoolean(), is(true));
    }
}
