package dev.mcstatus.watchtower.core.storage;

import java.util.function.IntSupplier;

/**
 * The Java feature release this process runs on. It is a fact about the JVM, not about one world, so it is not
 * on a handle. Tests replace it with {@link #override}; {@link #reset} puts the real one back.
 */
public final class JavaFeature {

    private static volatile IntSupplier source = JavaFeature::real;

    private JavaFeature() {
    }

    /** The feature number now, e.g. 21 or 24. */
    public static int current() {
        return source.getAsInt();
    }

    /** Replaces the answer until {@link #reset}. */
    public static void override(IntSupplier replacement) {
        source = java.util.Objects.requireNonNull(replacement, "replacement");
    }

    public static void reset() {
        source = JavaFeature::real;
    }

    private static int real() {
        return Runtime.version().feature();
    }
}
