package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;

public final class StorageBusyException extends IOException {

    public static final String MESSAGE = "WatchTower is busy saving. Try again.";

    public StorageBusyException() {
        super(MESSAGE);
    }
}
