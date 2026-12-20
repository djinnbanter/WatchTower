package dev.mcstatus.watchtower.runtime;

/** Hands a job body's caught failure to {@link Jobs}, which counts it, without changing the exception's meaning. */
public final class JobFailures {

    private JobFailures() {
    }

    /** {@code e} itself when unchecked, else a wrapper that keeps it as the cause (an interrupt stays recognisable). */
    public static RuntimeException unchecked(Exception e) {
        return e instanceof RuntimeException re ? re : new IllegalStateException(e.toString(), e);
    }
}
