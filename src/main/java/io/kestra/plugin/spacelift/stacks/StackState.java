package io.kestra.plugin.spacelift.stacks;

public enum StackState {
    NONE,
    INITIALIZING,
    PLANNING,
    FAILED,
    FINISHED,
    UNCONFIRMED,
    DISCARDED,
    CONFIRMED,
    APPLYING,
    STOPPED,
    DESTROYING,
    PREPARING,
    PREPARING_APPLY,
    REPLAN_REQUESTED,
    PREPARING_REPLAN,
    READY
}
