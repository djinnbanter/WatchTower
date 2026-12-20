package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;

@FunctionalInterface
public interface IoRunnable {
    void run() throws IOException;
}
