package io.kestra.plugin.spacelift;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.stacks.Get;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class SpaceliftClientTest {
    private static final String DOCUMENT = "query Probe { viewer { id } }";

    @Inject
    private RunContextFactory runContextFactory;

    private Get.GetBuilder<?, ?> connection(WireMockRuntimeInfo wm) {
        return Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .stackId(Property.ofValue("stack"));
    }

    @Test
    void exchangesTheRenderedSecretThenSendsTheSessionToken(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("viewer", """
            {"data":{"viewer":{"id":"me"}}}""");
        var runContext = runContextFactory.of(Map.of("keySecret", "s3cr3t"));

        try (var client = connection(wm).apiKeySecret(Property.ofExpression("{{ keySecret }}")).build().client(runContext)) {
            var data = client.query(DOCUMENT, Map.of());

            assertThat(data.path("viewer").path("id").asText(), is("me"));
        }

        var exchange = SpaceliftWireMock.lastRequest("apiKeyUser");
        assertThat(exchange.path("variables").path("id").asText(), is("key-id"));
        assertThat(exchange.path("variables").path("secret").asText(), is("s3cr3t"));
    }

    @Test
    void usesTheOidcTokenInPlaceOfTheSecret(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("viewer", """
            {"data":{"viewer":{"id":"me"}}}""");
        var runContext = runContextFactory.of(Map.of("token", "oidc-token"));

        try (var client = connection(wm).oidcToken(Property.ofExpression("{{ token }}")).build().client(runContext)) {
            client.query(DOCUMENT, Map.of());
        }

        assertThat(SpaceliftWireMock.lastRequest("apiKeyUser").path("variables").path("secret").asText(), is("oidc-token"));
    }

    @Test
    void rendersTheOidcTokenAgainOnEveryExchange(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("apiKeyUser"))
            .willReturn(okJson(SpaceliftWireMock.session(Instant.now().plusSeconds(5)))));
        SpaceliftWireMock.stubOperation("viewer", """
            {"data":{"viewer":{"id":"me"}}}""");

        // ofExpression already skips the cache, a property read from a flow does not.
        var cachedToken = Property.<String>builder().expression("{{ now() }}").build();
        try (var client = connection(wm).oidcToken(cachedToken).build().client(runContextFactory.of())) {
            client.query(DOCUMENT, Map.of());
            client.query(DOCUMENT, Map.of());
        }

        var exchanges = SpaceliftWireMock.requests("apiKeyUser");
        assertThat(exchanges.size(), is(2));
        assertThat(exchanges.getFirst().path("variables").path("secret").asText().equals(exchanges.getLast().path("variables").path("secret").asText()), is(false));
    }

    @Test
    void buildsUiLinksFromTheEndpointWhateverItsTrailingSlash(WireMockRuntimeInfo wm) throws Exception {
        try (var client = connection(wm).endpoint(Property.ofValue("%s/".formatted(wm.getHttpBaseUrl()))).apiKeySecret(Property.ofValue("s")).build().client(runContextFactory.of())) {
            assertThat(client.stackUrl("s1"), is("%s/stack/s1".formatted(wm.getHttpBaseUrl())));
            assertThat(client.runUrl("s1", "r1"), is("%s/stack/s1/run/r1".formatted(wm.getHttpBaseUrl())));
        }
    }

    @Test
    void rejectsBothSecretAndOidcToken(WireMockRuntimeInfo wm) throws Exception {
        try (var client = connection(wm).apiKeySecret(Property.ofValue("s")).oidcToken(Property.ofValue("t")).build().client(runContextFactory.of())) {
            var error = assertThrows(IllegalArgumentException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("only one of apiKeySecret or oidcToken"));
        }
    }

    @Test
    void rejectsNeitherSecretNorOidcToken(WireMockRuntimeInfo wm) throws Exception {
        try (var client = connection(wm).build().client(runContextFactory.of())) {
            var error = assertThrows(IllegalArgumentException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("No credentials are set"));
        }
    }

    @Test
    void explainsWhatToCheckWhenTheKeyIsRejected(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("apiKeyUser")).willReturn(aResponse().withStatus(401)));

        try (var client = connection(wm).apiKeySecret(Property.ofValue("bad")).build().client(runContextFactory.of())) {
            var error = assertThrows(IllegalStateException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("HTTP 401"));
            assertThat(error.getMessage(), containsString("apiKeyId and apiKeySecret"));
        }
    }

    @Test
    void pointsToTheIssuerAudienceAndSubjectWhenTheOidcTokenIsRejected(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("apiKeyUser")).willReturn(okJson("""
            {"errors":[{"message":"unauthorized"}],"data":null}""")));

        try (var client = connection(wm).oidcToken(Property.ofValue("token")).build().client(runContextFactory.of())) {
            var error = assertThrows(IllegalStateException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("unauthorized"));
            assertThat(error.getMessage(), containsString("issuer URL"));
            assertThat(error.getMessage(), containsString("audience"));
            assertThat(error.getMessage(), containsString("subject expression"));
        }
    }

    @Test
    void doesNotRetryAnUnknownHost() throws Exception {
        var task = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .endpoint(Property.ofValue("http://spacelift.invalid"))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("s"))
            .stackId(Property.ofValue("stack"))
            .build();

        try (var client = task.client(runContextFactory.of())) {
            var error = assertThrows(IllegalStateException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error instanceof SpaceliftTransientException, is(false));
            assertThat(error.getMessage(), containsString("check the endpoint"));
        }
    }

    @Test
    void retriesARefusedConnectionOnceTheEndpointHasAnswered() throws Exception {
        var server = new WireMockServer(options().dynamicPort());
        server.start();
        server.stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("apiKeyUser")).willReturn(okJson(SpaceliftWireMock.session(Instant.now().plusSeconds(3600)))));
        server.stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("viewer")).willReturn(okJson("""
            {"data":{"viewer":{"id":"me"}}}""")));
        var task = Get.builder()
            .id(IdUtils.create())
            .type(Get.class.getName())
            .endpoint(Property.ofValue(server.baseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("s"))
            .stackId(Property.ofValue("stack"))
            .build();

        try (var client = task.client(runContextFactory.of())) {
            client.query(DOCUMENT, Map.of());
            server.stop();

            var error = assertThrows(SpaceliftTransientException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("check the network"));
        }
    }

    @Test
    void reportsATimeoutAsTransient(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("apiKeyUser")).willReturn(okJson("{}").withFixedDelay(3000)));

        try (var client = SpaceliftClient.of(runContextFactory.of(), connection(wm).apiKeySecret(Property.ofValue("s")).build(), Duration.ofSeconds(1), Duration.ofSeconds(1))) {
            var error = assertThrows(SpaceliftTransientException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("did not answer"));
            assertThat(error.getMessage(), containsString("within 1s"));
        }
    }

    @Test
    void reportsGraphQlErrors(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("viewer", """
            {"errors":[{"message":"stack not found"},{"message":"second problem"}],"data":null}""");

        try (var client = connection(wm).apiKeySecret(Property.ofValue("s")).build().client(runContextFactory.of())) {
            var error = assertThrows(IllegalStateException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("stack not found, second problem"));
        }
    }

    @Test
    void reportsAnEmptyBody(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("viewer")).willReturn(aResponse().withStatus(200)));

        try (var client = connection(wm).apiKeySecret(Property.ofValue("s")).build().client(runContextFactory.of())) {
            var error = assertThrows(IllegalStateException.class, () -> client.query(DOCUMENT, Map.of()));

            assertThat(error.getMessage(), containsString("empty response"));
        }
    }

    @Test
    void exchangesAgainOnceTheSessionIsAboutToExpire(WireMockRuntimeInfo wm) throws Exception {
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("apiKeyUser"))
            .willReturn(okJson(SpaceliftWireMock.session(Instant.now().plusSeconds(5)))));
        SpaceliftWireMock.stubOperation("viewer", """
            {"data":{"viewer":{"id":"me"}}}""");

        try (var client = connection(wm).apiKeySecret(Property.ofValue("s")).build().client(runContextFactory.of())) {
            client.query(DOCUMENT, Map.of());
            client.query(DOCUMENT, Map.of());
        }

        assertThat(SpaceliftWireMock.requests("apiKeyUser").size(), is(2));
    }

    @Test
    void exchangesAgainWhenTheSessionIsRevoked(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("viewer")).inScenario("revoked")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withStatus(401))
            .willSetStateTo("renewed"));
        stubFor(post(urlEqualTo("/graphql")).withRequestBody(containing("viewer")).inScenario("revoked")
            .whenScenarioStateIs("renewed")
            .willReturn(okJson("""
                {"data":{"viewer":{"id":"me"}}}""")));

        try (var client = connection(wm).apiKeySecret(Property.ofValue("s")).build().client(runContextFactory.of())) {
            var data = client.query(DOCUMENT, Map.of());

            assertThat(data.path("viewer").path("id").asText(), is("me"));
        }

        assertThat(SpaceliftWireMock.requests("apiKeyUser").size(), is(2));
    }
}
