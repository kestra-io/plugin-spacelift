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
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class CreateTest {
    private static final String STACK = """
        {"id":"s1","name":"Network","state":"NONE","repository":"infrastructure","branch":"main","projectRoot":null,"labels":[],"space":"root","trackedCommit":null,"isDrifted":null,"blocker":null}""";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void createsTheStackFromTheProperties(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackCreate", """
            {"data":{"stackCreate":{"id":"s1","name":"Network","state":"NONE","repository":"infrastructure","branch":"main","projectRoot":null,"labels":[],"space":"root","trackedCommit":null,"isDrifted":null,"blocker":null}}}""");

        var output = Create.builder()
            .id(IdUtils.create())
            .type(Create.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .name(Property.ofValue("Network"))
            .repository(Property.ofValue("my-org/infrastructure"))
            .provider(Property.ofValue(VcsProvider.GITHUB))
            .vendor(Property.ofValue(Vendor.OPENTOFU))
            .branch(Property.ofValue("main"))
            .labels(Property.ofValue(List.of("staging")))
            .autodeploy(Property.ofValue(true))
            .input(Property.ofValue(Map.of("projectRoot", "network")))
            .build()
            .run(runContextFactory.of());

        assertThat(output.getId(), is("s1"));
        var variables = SpaceliftWireMock.lastRequest("stackCreate").path("variables");
        var input = variables.path("input");
        assertThat(input.path("name").asText(), is("Network"));
        assertThat(input.path("namespace").asText(), is("my-org"));
        assertThat(input.path("repository").asText(), is("infrastructure"));
        assertThat(input.path("provider").asText(), is("GITHUB"));
        assertThat(input.path("branch").asText(), is("main"));
        assertThat(input.path("labels").path(0).asText(), is("staging"));
        assertThat(input.path("autodeploy").asBoolean(), is(true));
        assertThat(input.has("administrative"), is(false));
        assertThat(input.path("projectRoot").asText(), is("network"));
        assertThat(input.path("vendorConfig").toString(), is("{\"opentofu\":{}}"));
        assertThat(variables.path("manageState").asBoolean(false), is(true));
    }

    private Create.CreateBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Create.builder()
            .id(IdUtils.create())
            .type(Create.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .name(Property.ofValue("Network"))
            .repository(Property.ofValue("my-org/infrastructure"))
            .provider(Property.ofValue(VcsProvider.GITHUB))
            .branch(Property.ofValue("main"));
    }

    @Test
    void sendsTheRequiredSettingsOfATerragruntStack(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackCreate", """
            {"data":{"stackCreate":STACK}}""".replace("STACK", STACK));

        builder(wm).vendor(Property.ofValue(Vendor.TERRAGRUNT)).build().run(runContextFactory.of());

        var config = SpaceliftWireMock.lastRequest("stackCreate").path("variables").path("input").path("vendorConfig");
        assertThat(config.path("terragrunt").size(), is(2));
        assertThat(config.path("terragrunt").path("useRunAll").asBoolean(true), is(false));
        assertThat(config.path("terragrunt").path("useSmartSanitization").asBoolean(true), is(false));
    }

    @Test
    void keepsTheTerragruntDefaultsWhenOnlyPartOfTheConfigIsGiven(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackCreate", """
            {"data":{"stackCreate":STACK}}""".replace("STACK", STACK));

        builder(wm).vendor(Property.ofValue(Vendor.TERRAGRUNT))
            .input(Property.ofValue(Map.of("vendorConfig", Map.of("terragrunt", Map.of("terragruntVersion", "0.67.0")))))
            .build().run(runContextFactory.of());

        var config = SpaceliftWireMock.lastRequest("stackCreate").path("variables").path("input").path("vendorConfig").path("terragrunt");
        assertThat(config.path("terragruntVersion").asText(), is("0.67.0"));
        assertThat(config.path("useRunAll").asBoolean(true), is(false));
        assertThat(config.path("useSmartSanitization").asBoolean(true), is(false));
    }

    @Test
    void rejectsAVendorConfigForAnotherVendor(WireMockRuntimeInfo wm) {
        var error = assertThrows(IllegalArgumentException.class, () -> builder(wm).vendor(Property.ofValue(Vendor.TERRAGRUNT))
            .input(Property.ofValue(Map.of("vendorConfig", Map.of("pulumi", Map.of("stackName", "dev")))))
            .build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("input.vendorConfig.terragrunt"));
    }

    @Test
    void namesTheRequiredFieldsOfAPulumiStackBeforeCallingSpacelift(WireMockRuntimeInfo wm) {
        var error = assertThrows(IllegalArgumentException.class, () -> builder(wm).vendor(Property.ofValue(Vendor.PULUMI)).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("loginURL, stackName"));
        assertThat(error.getMessage(), containsString("input.vendorConfig.pulumi"));
    }

    @Test
    void acceptsAPulumiStackWithItsSettings(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackCreate", """
            {"data":{"stackCreate":STACK}}""".replace("STACK", STACK));

        builder(wm).vendor(Property.ofValue(Vendor.PULUMI))
            .input(Property.ofValue(Map.of("vendorConfig", Map.of("pulumi", Map.of("loginURL", "https://api.pulumi.com", "stackName", "dev")))))
            .build().run(runContextFactory.of());

        var config = SpaceliftWireMock.lastRequest("stackCreate").path("variables").path("input").path("vendorConfig");
        assertThat(config.path("pulumi").path("stackName").asText(), is("dev"));
    }

    @Test
    void requiresTheProvider(WireMockRuntimeInfo wm) {
        var noProvider = assertThrows(IllegalArgumentException.class, () -> builder(wm).provider(null).build().run(runContextFactory.of()));

        assertThat(noProvider.getMessage(), containsString("provider is required"));
    }

    @Test
    void splitsTheRepositoryAtTheLastSlash(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("stackCreate", """
            {"data":{"stackCreate":STACK}}""".replace("STACK", STACK));

        builder(wm).repository(Property.ofValue("group/subgroup/infrastructure")).build().run(runContextFactory.of());

        var input = SpaceliftWireMock.lastRequest("stackCreate").path("variables").path("input");
        assertThat(input.path("namespace").asText(), is("group/subgroup"));
        assertThat(input.path("repository").asText(), is("infrastructure"));
    }

    @Test
    void rejectsARepositoryWithoutAnOwner(WireMockRuntimeInfo wm) {
        var error = assertThrows(IllegalArgumentException.class, () -> builder(wm).repository(Property.ofValue("infrastructure")).build().run(runContextFactory.of()));

        assertThat(error.getMessage(), containsString("owner/repository"));
    }
}
