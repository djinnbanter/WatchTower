package dev.mcstatus.watchtower.core.storage;

import java.io.IOException;

/** Thrown at once by every save after the storage writer has failed. */
public final class StorageStoppedException extends IOException {

    private final String detail;

    public StorageStoppedException(String detail, Throwable cause) {
        super("storage stopped saving", cause);
        this.detail = detail;
    }

    public String detail() {
        return detail;
    }
}
