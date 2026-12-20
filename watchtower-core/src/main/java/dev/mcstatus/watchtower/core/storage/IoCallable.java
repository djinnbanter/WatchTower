package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;

@FunctionalInterface
public interface IoCallable<T> {
    T call() throws IOException;
}
