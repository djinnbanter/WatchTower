package dev.mcstatus.watchtower.runtime;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A job that runs on request, never twice at once. {@link #start} answers {@link Started} with the run's result,
 * or {@link AlreadyRunning} while an earlier run is still going. The flight is released when the run ends, whether
 * it returned or threw, and when the executor refuses the run.
 *
 * <p>Made by {@link Jobs#singleFlight}; the same name always gives the same object, so callers that share a name
 * share the guard. It keeps working across a stop once {@link Jobs#start} is called again.
 */
public final class SingleFlight<T> {

    private final String name;
    private final Owner owner;
    private final Function<Callable<?>, Start<?>> starter;
    private final BooleanSupplier running;

    SingleFlight(String name, Owner owner, Function<Callable<?>, Start<?>> starter, BooleanSupplier running) {
        this.name = name;
        this.owner = owner;
        this.starter = starter;
        this.running = running;
    }

    public String name() {
        return name;
    }

    public Owner owner() {
        return owner;
    }

    /**
     * Starts {@code work} unless a run is in progress.
     *
     * @throws JobsStopped when this job's owner is stopped
     * @throws java.util.concurrent.RejectedExecutionException when the executor refuses the run (the flight is
     *                                                         released first)
     */
    @SuppressWarnings("unchecked")
    public Start<T> start(Callable<T> work) {
        return (Start<T>) starter.apply(work);
    }

    /** True while a run is in progress. */
    public boolean isRunning() {
        return running.getAsBoolean();
    }

    /** The answer to {@link #start}. */
    public sealed interface Start<T> permits Started, AlreadyRunning {
    }

    /** The run was started; {@code result} completes with its value, or exceptionally with what it threw. */
    public record Started<T>(CompletableFuture<T> result) implements Start<T> {
    }

    /** An earlier run is still going; nothing was started. */
    public record AlreadyRunning<T>() implements Start<T> {
    }
}
