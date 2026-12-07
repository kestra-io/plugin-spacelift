package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.models.flows.State;

import java.util.Optional;

public enum RunState {
    UNKNOWN,
    QUEUED,
    CANCELED,
    INITIALIZING,
    PLANNING,
    FAILED,
    FINISHED,
    UNCONFIRMED,
    DISCARDED,
    CONFIRMED,
    APPLYING,
    PERFORMING,
    STOPPED,
    DESTROYING,
    PREPARING,
    PREPARING_APPLY,
    SKIPPED,
    REPLAN_REQUESTED,
    PENDING,
    PREPARING_REPLAN,
    READY,
    PENDING_REVIEW;

    static Optional<State.Type> taskState(String apiValue) {
        if (apiValue == null) {
            return Optional.empty();
        }
        return switch (apiValue) {
            case "FAILED" -> Optional.of(State.Type.FAILED);
            case "CANCELED", "DISCARDED", "STOPPED" -> Optional.of(State.Type.WARNING);
            default -> Optional.empty();
        };
    }
}
