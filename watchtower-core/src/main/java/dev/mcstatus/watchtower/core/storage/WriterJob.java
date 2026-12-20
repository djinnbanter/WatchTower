package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** A task queued for the storage writer thread. */
public final class WriterJob<T> {

    private static final int QUEUED = 0;
    private static final int STARTED = 1;
    private static final int CANCELLED = 2;

    private final Callable<T> task;
    private final CompletableFuture<T> future = new CompletableFuture<>();
    private final AtomicInteger state = new AtomicInteger(QUEUED);

    WriterJob(Callable<T> task) {
        this.task = task;
    }

    /** A job already completed with {@code e}. It is never queued and its task never runs. */
    static <T> WriterJob<T> failed(IOException e) {
        WriterJob<T> job = new WriterJob<>(() -> {
            throw e;
        });
        job.state.set(CANCELLED);
        job.future.completeExceptionally(e);
        return job;
    }

    /** Completes a still-queued job with {@code e} so it never runs. A started job is left alone. */
    void failIfQueued(IOException e) {
        if (state.compareAndSet(QUEUED, CANCELLED)) {
            future.completeExceptionally(e);
        }
    }

    /**
     * Completes a started job with {@code e} without waiting for it, for a writer that has stopped while the job
     * runs. The task keeps running; whatever it returns later is ignored.
     */
    void failStarted(IOException e) {
        future.completeExceptionally(e);
    }

    public CompletableFuture<T> done() {
        return future;
    }

    /**
     * Waits up to {@code timeoutMs}. A job still queued then is cancelled, never runs, and this throws
     * {@link StorageBusyException}. A job already started gets {@code startedGraceMs} more; if it is still
     * running after that this throws {@link StorageBusyException} and the job keeps running.
     */
    public T await(long timeoutMs, long startedGraceMs) throws IOException {
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            if (state.compareAndSet(QUEUED, CANCELLED)) {
                future.completeExceptionally(new StorageBusyException());
                throw new StorageBusyException();
            }
        } catch (ExecutionException e) {
            throw unwrap(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for storage writer job", e);
        }
        try {
            return future.get(startedGraceMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new StorageBusyException();
        } catch (ExecutionException e) {
            throw unwrap(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for storage writer job", e);
        }
    }

    T awaitWithoutCancel(long timeoutMs) throws IOException {
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("timed out waiting for storage writer job", e);
        } catch (ExecutionException e) {
            throw unwrap(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for storage writer job", e);
        }
    }

    void run() {
        if (!state.compareAndSet(QUEUED, STARTED)) {
            future.completeExceptionally(new StorageBusyException());
            return;
        }
        try {
            future.complete(task.call());
        } catch (Throwable t) {
            future.completeExceptionally(t);
            if (t instanceof VirtualMachineError vme) {
                throw vme;
            }
        }
    }

    private static IOException unwrap(ExecutionException e) {
        Throwable cause = e.getCause();
        if (cause instanceof IOException io) {
            return io;
        }
        if (cause instanceof RuntimeException runtime) {
            throw runtime;
        }
        return new IOException("storage writer job failed", cause);
    }
}
