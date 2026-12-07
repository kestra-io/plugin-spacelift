package io.kestra.plugin.spacelift;

import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;

public interface SpaceliftConnectionInterface {
    String ENDPOINT_TITLE = "Spacelift account endpoint";
    String ENDPOINT_DESCRIPTION = "Base URL of your Spacelift account, for example `https://my-account.app.spacelift.io`.";
    String API_KEY_ID_TITLE = "API key ID";
    String API_KEY_ID_DESCRIPTION = "ID of the Spacelift API key. Required with both `apiKeySecret` and `oidcToken`.";
    String API_KEY_SECRET_TITLE = "API key secret";
    String API_KEY_SECRET_DESCRIPTION = """
        Secret of the Spacelift API key. Set exactly one of `apiKeySecret` or `oidcToken`. \
        The secret is exchanged for a short-lived session token on every run.""";
    String OIDC_TOKEN_TITLE = "OIDC token";
    String OIDC_TOKEN_DESCRIPTION = """
        OIDC token that replaces the API key secret for an OIDC-based Spacelift API key, \
        for example `{{ oidcToken(audience='my-account.app.spacelift.io') }}`. \
        Set exactly one of `apiKeySecret` or `oidcToken`. The value is rendered again on every token exchange.""";

    Property<String> getEndpoint();

    Property<String> getApiKeyId();

    Property<String> getApiKeySecret();

    default Property<String> getOidcToken() {
        return null;
    }

    default SpaceliftClient client(RunContext runContext) throws Exception {
        return SpaceliftClient.of(runContext, this);
    }
}
