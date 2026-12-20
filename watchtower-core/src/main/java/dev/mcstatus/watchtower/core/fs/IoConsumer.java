package dev.mcstatus.watchtower.core.fs;

import java.io.IOException;

/** A body that may throw {@link IOException}, for {@link SafeFiles#writeStream}. */
@FunctionalInterface
public interface IoConsumer<T> {

    void accept(T value) throws IOException;
}
