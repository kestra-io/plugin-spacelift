package io.kestra.plugin.spacelift.runs;

import io.kestra.core.models.flows.State;

import java.util.Arrays;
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

    // Empty for a null state or one this plugin does not know yet.
    public static Optional<RunState> of(String apiValue) {
        return Arrays.stream(values()).filter(state -> state.name().equals(apiValue)).findFirst();
    }

    public static Optional<State.Type> taskState(String apiValue) {
        return of(apiValue).flatMap(state -> switch (state) {
            case FAILED -> Optional.of(State.Type.FAILED);
            case CANCELED, DISCARDED, STOPPED -> Optional.of(State.Type.WARNING);
            default -> Optional.empty();
        });
    }

    public boolean isFinal() {
        return switch (this) {
            case FINISHED, FAILED, CANCELED, DISCARDED, STOPPED, SKIPPED -> true;
            default -> false;
        };
    }

    // States before the apply, where runDiscard can still stop the run.
    public boolean isDiscardable() {
        return switch (this) {
            case QUEUED, PENDING, PENDING_REVIEW, READY, UNCONFIRMED -> true;
            default -> false;
        };
    }
}
