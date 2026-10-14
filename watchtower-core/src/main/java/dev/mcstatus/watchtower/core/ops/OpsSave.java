package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;

import java.io.IOException;

/** What a save body can see and do. */
public interface OpsSave {

    /** The loaded document. Changes made here are what gets written. */
    JsonObject document();

    /** False only for a file store built without a state file. */
    boolean sequenced();

    /**
     * Adds one to ops_cache_seq and returns the new value. At most once per save: a second call throws
     * {@link IllegalStateException}, as does a call on a store with no counter or after {@link #skipWrite()}. A
     * bump takes effect at once and is not undone if the body later throws.
     */
    int bumpSeq() throws IOException;

    /** Nothing is written. Throws {@link IllegalStateException} after {@link #bumpSeq()}. */
    void skipWrite();
}
