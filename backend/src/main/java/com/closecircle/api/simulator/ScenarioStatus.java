package com.closecircle.api.simulator;

/** {@code COMPLETED} is never stored: a {@code RUNNING} scenario whose end time has passed is reported as completed. */
public enum ScenarioStatus {
    RUNNING, STOPPED, COMPLETED
}
