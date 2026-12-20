package dev.mcstatus.watchtower.runtime;

import java.util.function.BooleanSupplier;

/** A registered periodic, one-shot or thread job. Made by {@link Jobs}; cancel it to stop just this job. */
public final class JobHandle {

    private final String name;
    private final Owner owner;
    private final JobStatus.Kind kind;
    private final Runnable canceller;
    private final BooleanSupplier active;

    JobHandle(String name, Owner owner, JobStatus.Kind kind, Runnable canceller, BooleanSupplier active) {
        this.name = name;
        this.owner = owner;
        this.kind = kind;
        this.canceller = canceller;
        this.active = active;
    }

    public String name() {
        return name;
    }

    public Owner owner() {
        return owner;
    }

    public JobStatus.Kind kind() {
        return kind;
    }

    /** Stops later runs and interrupts a run in progress. Does not wait. Safe to call twice. */
    public void cancel() {
        canceller.run();
    }

    /** True until this job is cancelled, replaced or stopped. */
    public boolean isActive() {
        return active.getAsBoolean();
    }
}
