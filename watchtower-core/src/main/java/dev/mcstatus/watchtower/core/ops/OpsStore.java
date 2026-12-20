package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;

/**
 * The one door to the ops data: the issues ledger, the named sections and the scalars kept in
 * {@code ops-cache.json}. Callers read and save through this, not through the file. Support export still reads
 * the file directly until a later sprint.
 */
public interface OpsStore {

    /**
     * The whole document, as ops-cache.json reads today. A private copy: changing it changes nothing. An empty
     * store reads as {@code {"schema_version": 3}}. A read does not wait for a save in progress; it returns the
     * last document that was saved.
     */
    JsonObject readDocument() throws IOException;

    /**
     * One top-level key, or null when it is absent. Any top-level key can be asked for: sections are objects or
     * arrays, and scalars are returned too. The result is a private copy.
     */
    JsonElement readSection(String section) throws IOException;

    /**
     * One save: read, change, write, under one lock, so saves on one store do not interleave. Returns the
     * document the body edited. That document may still contain members whose value is JSON null, although those
     * are not stored. If the body throws, nothing is written and the exception propagates.
     */
    JsonObject save(OpsChange change) throws IOException;

    /**
     * The state file this store counts through, or null when it keeps no counter. Reviewed acks live there, so a
     * ledger refresh can drop the ack of a review that ended with its row.
     */
    default java.nio.file.Path statePath() {
        return null;
    }

    void flush() throws IOException;

    void close() throws IOException;
}
