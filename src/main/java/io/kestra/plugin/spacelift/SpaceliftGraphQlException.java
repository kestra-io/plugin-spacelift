package io.kestra.plugin.spacelift;

public class SpaceliftGraphQlException extends IllegalStateException {
    public SpaceliftGraphQlException(String errors) {
        super("Spacelift returned a GraphQL error: %s".formatted(errors));
    }
}
