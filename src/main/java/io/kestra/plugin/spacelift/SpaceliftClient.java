package io.kestra.plugin.spacelift;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientRequestException;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.TimeoutConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import org.apache.commons.lang3.StringUtils;

import java.io.Closeable;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLException;

public final class SpaceliftClient implements Closeable {
    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration READ_IDLE_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration RENEW_MARGIN = Duration.ofSeconds(30);
    private static final int MAX_ERROR_BODY_LENGTH = 300;

    private static final String EXCHANGE_MUTATION = """
        mutation ApiKeyUser($id: ID!, $secret: String!) {
          apiKeyUser(id: $id, secret: $secret) { jwt validUntil }
        }""";

    private final RunContext runContext;
    private final SpaceliftConnectionInterface connection;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final URI graphqlUri;
    private final String apiKeyId;
    private final Duration readIdleTimeout;

    private boolean isOidc;
    private boolean hasConnected;
    private String jwt;
    private Instant jwtValidUntil = Instant.EPOCH;

    private SpaceliftClient(RunContext runContext, SpaceliftConnectionInterface connection, HttpClient httpClient, String baseUrl, String apiKeyId, Duration readIdleTimeout) {
        this.runContext = runContext;
        this.connection = connection;
        this.httpClient = httpClient;
        this.baseUrl = baseUrl;
        this.graphqlUri = URI.create("%s/graphql".formatted(baseUrl));
        this.apiKeyId = apiKeyId;
        this.readIdleTimeout = readIdleTimeout;
    }

    public static SpaceliftClient of(RunContext runContext, SpaceliftConnectionInterface connection) throws Exception {
        return of(runContext, connection, CONNECT_TIMEOUT, READ_IDLE_TIMEOUT);
    }

    public static SpaceliftClient of(RunContext runContext, SpaceliftConnectionInterface connection, Duration connectTimeout, Duration readIdleTimeout) throws Exception {
        var rEndpoint = runContext.render(connection.getEndpoint()).as(String.class)
            .filter(StringUtils::isNotBlank)
            .orElseThrow(() -> new IllegalArgumentException("endpoint is required, set it to your account URL such as https://my-account.app.spacelift.io"));
        var rApiKeyId = runContext.render(connection.getApiKeyId()).as(String.class)
            .filter(StringUtils::isNotBlank)
            .orElseThrow(() -> new IllegalArgumentException("apiKeyId is required, copy it from the API key page of your Spacelift account"));

        var httpClient = HttpClient.builder()
            .runContext(runContext)
            .configuration(HttpConfiguration.builder()
                .timeout(TimeoutConfiguration.builder()
                    .connectTimeout(Property.ofValue(connectTimeout))
                    .readIdleTimeout(Property.ofValue(readIdleTimeout))
                    .build())
                .build())
            .build();

        return new SpaceliftClient(runContext, connection, httpClient, StringUtils.removeEnd(rEndpoint.trim(), "/"), rApiKeyId, readIdleTimeout);
    }

    public String stackUrl(String stackId) {
        return "%s/stack/%s".formatted(baseUrl, stackId);
    }

    public String runUrl(String stackId, String runId) {
        return "%s/run/%s".formatted(stackUrl(stackId), runId);
    }

    // Returns the data node, throws IllegalStateException on an error status, a GraphQL error or an empty body.
    public JsonNode query(String document, Map<String, Object> variables) throws Exception {
        ensureSession();
        try {
            return send(document, variables, jwt);
        } catch (HttpClientResponseException e) {
            if (e.getResponse().getStatus().getCode() != 401) {
                throw httpFailure(e, false);
            }
        }

        // The session may have been revoked before its expiry, so renew once and retry.
        exchange();
        try {
            return send(document, variables, jwt);
        } catch (HttpClientResponseException e) {
            throw httpFailure(e, false);
        }
    }

    private void ensureSession() throws Exception {
        if (jwt == null || Instant.now().plus(RENEW_MARGIN).isAfter(jwtValidUntil)) {
            exchange();
        }
    }

    private void exchange() throws Exception {
        var secret = resolveSecret();
        JsonNode data;
        try {
            data = send(EXCHANGE_MUTATION, Map.of("id", apiKeyId, "secret", secret), null);
        } catch (HttpClientResponseException e) {
            throw httpFailure(e, true);
        } catch (SpaceliftGraphQlException e) {
            throw new IllegalStateException("%s. Spacelift refused to exchange the credentials for a session token. %s".formatted(e.getMessage(), credentialsHint()), e);
        }

        var user = data.path("apiKeyUser");
        var token = user.path("jwt").asText(null);
        if (StringUtils.isBlank(token)) {
            throw new IllegalStateException("Spacelift returned no session token. %s".formatted(credentialsHint()));
        }

        jwt = token;
        var validUntil = user.path("validUntil").asLong(0);
        jwtValidUntil = validUntil > 0 ? Instant.ofEpochSecond(validUntil) : Instant.now().plus(Duration.ofMinutes(5));
    }

    private String resolveSecret() throws Exception {
        var rSecret = renderSecret(connection.getApiKeySecret());
        var rOidc = renderSecret(connection.getOidcToken());

        if (rSecret.isPresent() && rOidc.isPresent()) {
            throw new IllegalArgumentException("Set only one of apiKeySecret or oidcToken, not both");
        }
        isOidc = rOidc.isPresent();
        return rSecret.or(() -> rOidc)
            .orElseThrow(() -> new IllegalArgumentException("No credentials are set, set apiKeySecret (or oidcToken on a task) to authenticate with Spacelift"));
    }

    // Property caches its rendered value, which would freeze an expiring OIDC token for the whole task.
    private Optional<String> renderSecret(Property<String> secret) throws Exception {
        return secret == null ? Optional.empty() : runContext.render(secret).skipCache().as(String.class).filter(StringUtils::isNotBlank);
    }

    private String credentialsHint() {
        return isOidc
            ? "Check the issuer URL, the audience and the subject expression configured on the OIDC API key in Spacelift, and that the token was issued for the same audience."
            : "Check the apiKeyId and apiKeySecret values.";
    }

    private JsonNode send(String document, Map<String, Object> variables, String bearer) throws Exception {
        var builder = HttpRequest.builder()
            .method("POST")
            .uri(graphqlUri)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .body(HttpRequest.JsonRequestBody.builder()
                .content(Map.of("query", document, "variables", variables))
                .build());
        if (bearer != null) {
            builder.addHeader("Authorization", "Bearer %s".formatted(bearer));
        }

        String body;
        try {
            body = httpClient.request(builder.build(), String.class).getBody();
        } catch (HttpClientRequestException e) {
            throw transportFailure(e);
        } catch (RuntimeException e) {
            // The core client wraps read timeouts and other transport errors in a bare RuntimeException.
            if (e.getCause() instanceof IOException) {
                throw transportFailure(e);
            }
            throw e;
        }
        hasConnected = true;
        if (StringUtils.isBlank(body)) {
            throw new IllegalStateException("Spacelift returned an empty response from %s, check the endpoint URL".formatted(graphqlUri));
        }

        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("Spacelift returned a response that is not JSON, check that endpoint points to your Spacelift account", e);
        }

        var errors = root.path("errors");
        if (errors.isArray() && !errors.isEmpty()) {
            var messages = new ArrayList<String>();
            errors.forEach(error -> messages.add(error.path("message").asText("unknown error")));
            throw new SpaceliftGraphQlException(String.join(", ", messages));
        }

        var data = root.path("data");
        if (data.isMissingNode() || data.isNull()) {
            throw new IllegalStateException("Spacelift returned no data for the request");
        }
        return data;
    }

    private IllegalStateException transportFailure(Exception e) {
        var causes = new ArrayList<Throwable>();
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            causes.add(cause);
        }
        var detail = ": %s".formatted(causes.getLast().getMessage());

        if (causes.stream().anyMatch(InterruptedIOException.class::isInstance)) {
            return new SpaceliftTransientException("Spacelift did not answer at %s within %ds%s".formatted(graphqlUri, readIdleTimeout.toSeconds(), detail), e);
        }
        // After a first answer the endpoint is known to be right, so a refused connection or a DNS failure is a passing outage.
        var isReachabilityFailure = causes.stream().anyMatch(cause -> cause instanceof UnknownHostException || cause instanceof ConnectException);
        if (causes.stream().anyMatch(SSLException.class::isInstance) || (isReachabilityFailure && !hasConnected)) {
            return new IllegalStateException("Could not connect to Spacelift at %s, check the endpoint%s".formatted(graphqlUri, detail), e);
        }
        return new SpaceliftTransientException("The connection to Spacelift at %s failed, check the network%s".formatted(graphqlUri, detail), e);
    }

    private IllegalStateException httpFailure(HttpClientResponseException e, boolean isExchange) {
        var status = e.getResponse().getStatus().getCode();
        var detail = switch (status) {
            case 401 -> isExchange
                ? "Spacelift rejected the credentials. %s".formatted(credentialsHint())
                : "Spacelift rejected the session token. Check that the API key still exists and is not revoked";
            case 403 -> "The API key is not allowed to do this. Grant it a role on the space of the stack";
            case 404 -> "Nothing answers at the endpoint. Check that endpoint is your account URL such as https://my-account.app.spacelift.io";
            case 429 -> "Spacelift rate limited the request. Retry later";
            default -> status >= 500
                ? "Spacelift had an internal error. Retry later"
                : "Spacelift rejected the request%s".formatted(bodyExcerpt(e));
        };
        var message = "Spacelift API returned HTTP %d. %s".formatted(status, detail);
        return status == 429 || status >= 500 ? new SpaceliftTransientException(message, e) : new IllegalStateException(message, e);
    }

    private static String bodyExcerpt(HttpClientResponseException e) {
        var body = e.getResponse().getBody();
        return body == null ? "" : ": %s".formatted(StringUtils.abbreviate(String.valueOf(body), MAX_ERROR_BODY_LENGTH));
    }

    @Override
    public void close() throws IOException {
        httpClient.close();
    }
}
