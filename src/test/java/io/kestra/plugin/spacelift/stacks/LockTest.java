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
class LockTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void locksTheStackWithTheNote(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackLock", """
            {"data":{"stackLock":{"id":"infra-prod"}}}""");

        Lock.builder()
            .id(IdUtils.create())
            .type(Lock.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .note(Property.ofValue("migration"))
            .build()
            .run(runContextFactory.of());

        var variables = SpaceliftWireMock.lastRequest("stackLock").path("variables");
        assertThat(variables.path("stack").asText(), is("infra-prod"));
        assertThat(variables.path("note").asText(), is("migration"));
    }
}
