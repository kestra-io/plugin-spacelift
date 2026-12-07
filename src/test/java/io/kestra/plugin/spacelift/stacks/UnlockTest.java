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
class UnlockTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void unlocksTheStack(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackUnlock", """
            {"data":{"stackUnlock":{"id":"infra-prod"}}}""");

        Unlock.builder()
            .id(IdUtils.create())
            .type(Unlock.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .build()
            .run(runContextFactory.of());

        assertThat(SpaceliftWireMock.lastRequest("stackUnlock").path("variables").path("stack").asText(), is("infra-prod"));
    }
}
