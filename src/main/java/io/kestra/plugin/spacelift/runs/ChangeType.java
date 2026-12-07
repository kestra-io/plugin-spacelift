package io.kestra.plugin.spacelift.runs;

import java.util.Arrays;

public enum ChangeType {
    ADD,
    CHANGE,
    DELETE,
    REPLACE_CREATE_BEFORE_DESTROY,
    REPLACE_DESTROY_BEFORE_CREATE,
    NOOP,
    READ,
    IMPORT,
    FORGET,
    CREATE_AFTER_FORGOTTEN,
    OK,
    SKIPPED,
    RESCUED,
    IGNORED,
    UNREACHABLE,
    FAILED,
    UNKNOWN;

    // A value this plugin does not know yet maps to UNKNOWN instead of failing the task.
    static ChangeType of(String apiValue) {
        return Arrays.stream(values()).filter(type -> type.name().equals(apiValue)).findFirst().orElse(UNKNOWN);
    }
}
