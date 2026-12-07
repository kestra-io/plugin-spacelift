package io.kestra.plugin.spacelift;

import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
public abstract class AbstractSpaceliftTask extends Task implements SpaceliftConnectionInterface {
    @Schema(title = ENDPOINT_TITLE, description = ENDPOINT_DESCRIPTION)
    @NotNull
    @PluginProperty(group = "connection")
    protected Property<String> endpoint;

    @Schema(title = API_KEY_ID_TITLE, description = API_KEY_ID_DESCRIPTION)
    @NotNull
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    protected Property<String> apiKeyId;

    @Schema(title = API_KEY_SECRET_TITLE, description = API_KEY_SECRET_DESCRIPTION)
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    protected Property<String> apiKeySecret;

    @Schema(title = OIDC_TOKEN_TITLE, description = OIDC_TOKEN_DESCRIPTION)
    @PluginProperty(secret = true, group = "connection")
    @ToString.Exclude
    protected Property<String> oidcToken;
}
