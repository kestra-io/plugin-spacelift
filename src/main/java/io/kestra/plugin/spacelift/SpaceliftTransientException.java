package io.kestra.plugin.spacelift;

public class SpaceliftTransientException extends IllegalStateException {
    public SpaceliftTransientException(String message, Throwable cause) {
        super(message, cause);
    }
}
