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

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class GetTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Get task(WireMockRuntimeInfo wm) {
        return Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .build();
    }

    @Test
    void returnsTheStack(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query Stack(", """
            {"data":{"stack":{"id":"infra-prod","name":"Infra prod","state":"FAILED","namespace":"acme","repository":"infrastructure","branch":"main",
            "projectRoot":"network","labels":["production","aws"],"space":"root","trackedCommit":{"hash":"abc123"},
            "isDrifted":true,"blocker":{"id":"01RUN"}}}}""");

        var output = task(wm).run(runContextFactory.of());

        assertThat(output.getId(), is("infra-prod"));
        assertThat(output.getState(), is("FAILED"));
        assertThat(output.getRepository(), is("acme/infrastructure"));
        assertThat(output.getLabels(), is(List.of("production", "aws")));
        assertThat(output.getTrackedCommit(), is("abc123"));
        assertThat(output.getIsDrifted(), is(true));
        assertThat(output.getBlockingRunId(), is("01RUN"));
        assertThat(SpaceliftWireMock.lastRequest("query Stack(").path("variables").path("id").asText(), is("infra-prod"));
    }

    @Test
    void returnsTheBareRepositoryNameWithoutAnOwner(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query Stack(", """
            {"data":{"stack":{"id":"infra-prod","name":"Infra prod","state":"FINISHED","namespace":"","repository":"infrastructure","branch":"main",
            "projectRoot":null,"labels":[],"space":"root","trackedCommit":null,"isDrifted":null,"blocker":null}}}""");

        var output = task(wm).run(runContextFactory.of());

        assertThat(output.getRepository(), is("infrastructure"));
    }

    @Test
    void failsWhenTheStackDoesNotExist(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query Stack(", """
            {"data":{"stack":null}}""");

        var error = assertThrows(IllegalStateException.class, () -> task(wm).run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("'infra-prod' was not found"));
    }

    @Test
    void failsOnGraphQlErrors(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query Stack(", """
            {"errors":[{"message":"not allowed"}],"data":null}""");

        var error = assertThrows(IllegalStateException.class, () -> task(wm).run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("not allowed"));
    }
}
