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

import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class UpdateTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static void stubCurrentStack() {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query StackDefinition", """
            {"data":{"stack":{"administrative":false,"autodeploy":false,"autoretry":false,"branch":"main","description":null,
            "labels":["staging"],"localPreviewEnabled":false,"name":"Network","namespace":"acme","projectRoot":"network",
            "protectFromDeletion":false,"repository":"infrastructure","runnerImage":null,"space":"root","githubActionDeploy":false,"isDisabled":false,"skipVendorBinaryDownload":false,"terraformVersion":null,
            "enableWellKnownSecretMasking":false,"enableSensitiveOutputUpload":false,"provider":"GITHUB","repositoryURL":null,
            "additionalProjectGlobs":[],"gitSparseCheckoutPaths":[],"workerPool":{"id":"pool-1"},"vcsIntegration":{"id":"default"},"vendorConfig":{"__typename":"StackConfigVendorOpenTofu","version":"1.8.0","workspace":null,"useSmartSanitization":false,"externalStateAccessEnabled":false,"concise":false,"enableCPUProfiling":false,"openTofuWorkflowTool":"OPENTOFU"},
            "hooks":{"afterApply":[],"afterDestroy":[],"afterInit":[],"afterPerform":[],"afterPlan":[],"afterRun":[],
            "beforeApply":[],"beforeDestroy":[],"beforeInit":["terraform fmt"],"beforePerform":[],"beforePlan":[]}}}}""");
    }

    @Test
    void sendsTheCurrentDefinitionWithTheChanges(WireMockRuntimeInfo wm) throws Exception {
        stubCurrentStack();
        SpaceliftWireMock.stubOperation("mutation StackUpdate", """
            {"data":{"stackUpdate":{"id":"s1","name":"Network","state":"NONE","repository":"infrastructure","branch":"main","projectRoot":null,"labels":[],"space":"root","trackedCommit":null,"isDrifted":null,"blocker":null}}}""");

        var output = Update.builder()
            .id(IdUtils.create())
            .type(Update.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("network"))
            .branch(Property.ofValue("release"))
            .autodeploy(Property.ofValue(true))
            .build()
            .run(runContextFactory.of());

        assertThat(output.getId(), is("s1"));
        var request = SpaceliftWireMock.lastRequest("mutation StackUpdate").path("variables");
        assertThat(request.path("id").asText(), is("network"));
        var input = request.path("input");
        assertThat(input.path("branch").asText(), is("release"));
        assertThat(input.path("autodeploy").asBoolean(), is(true));
        assertThat(input.path("name").asText(), is("Network"));
        assertThat(input.path("projectRoot").asText(), is("network"));
        assertThat(input.path("workerPool").asText(), is("pool-1"));
        assertThat(input.path("beforeInit").path(0).asText(), is("terraform fmt"));
        assertThat(input.path("namespace").asText(), is("acme"));
        assertThat(input.path("provider").asText(), is("GITHUB"));
        assertThat(input.has("vcsIntegrationId"), is(false));
        assertThat(input.path("vendorConfig").path("opentofu").path("workflowTool").asText(), is("OPENTOFU"));
        assertThat(input.path("vendorConfig").path("opentofu").path("version").asText(), is("1.8.0"));
        assertThat(input.path("vendorConfig").path("opentofu").has("workspace"), is(false));
        assertThat(input.path("vendorConfig").has("terraform"), is(false));
        assertThat(input.has("description"), is(false));
        assertThat(input.has("hooks"), is(false));
    }

    @Test
    void mergesAPartialVendorConfigIntoTheCurrentOne(WireMockRuntimeInfo wm) throws Exception {
        stubCurrentStack();
        SpaceliftWireMock.stubOperation("mutation StackUpdate", """
            {"data":{"stackUpdate":{"id":"s1","name":"Network","state":"NONE","repository":"infrastructure","branch":"main","projectRoot":null,"labels":[],"space":"root","trackedCommit":null,"isDrifted":null,"blocker":null}}}""");

        builder(wm).input(Property.ofValue(Map.of("vendorConfig", Map.of("opentofu", Map.of("version", "1.9.0"))))).build().run(runContextFactory.of());

        var config = SpaceliftWireMock.lastRequest("mutation StackUpdate").path("variables").path("input").path("vendorConfig").path("opentofu");
        assertThat(config.path("version").asText(), is("1.9.0"));
        assertThat(config.path("workflowTool").asText(), is("OPENTOFU"));
        assertThat(config.path("useSmartSanitization").asBoolean(true), is(false));
    }

    @Test
    void refusesAVendorConfigOfAnotherVendor(WireMockRuntimeInfo wm) throws Exception {
        stubCurrentStack();

        var error = assertThrows(IllegalArgumentException.class, () -> builder(wm).input(Property.ofValue(Map.of("vendorConfig", Map.of("terraform", Map.of("version", "1.5.0"))))).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("terraform"));
        assertThat(error.getMessage(), containsString("'opentofu'"));
        assertThat(SpaceliftWireMock.requests("mutation StackUpdate").isEmpty(), is(true));
    }

    @Test
    void refusesAVendorConfigItDoesNotKnow(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query StackDefinition", """
            {"data":{"stack":{"branch":"main","vendorConfig":{"__typename":"StackConfigVendorNewTool"}}}}""");

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("StackConfigVendorNewTool"));
        assertThat(error.getMessage(), containsString("input.vendorConfig"));
        assertThat(SpaceliftWireMock.requests("mutation StackUpdate").isEmpty(), is(true));
    }

    @Test
    void splitsTheRepositoryAtTheLastSlash(WireMockRuntimeInfo wm) throws Exception {
        stubCurrentStack();
        SpaceliftWireMock.stubOperation("mutation StackUpdate", """
            {"data":{"stackUpdate":{"id":"s1","name":"Network","state":"NONE","repository":"infrastructure","branch":"main","projectRoot":null,"labels":[],"space":"root","trackedCommit":null,"isDrifted":null,"blocker":null}}}""");

        builder(wm).repository(Property.ofValue("group/sub/other")).build().run(runContextFactory.of());

        var input = SpaceliftWireMock.lastRequest("mutation StackUpdate").path("variables").path("input");
        assertThat(input.path("namespace").asText(), is("group/sub"));
        assertThat(input.path("repository").asText(), is("other"));
    }

    @Test
    void failsWhenTheStackDoesNotExist(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query StackDefinition", """
            {"data":{"stack":null}}""");

        var error = assertThrows(IllegalStateException.class, () -> builder(wm).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("'network' was not found"));
        assertThat(SpaceliftWireMock.requests("mutation StackUpdate").isEmpty(), is(true));
    }

    private Update.UpdateBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Update.builder()
            .id(IdUtils.create())
            .type(Update.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("network"));
    }
}
