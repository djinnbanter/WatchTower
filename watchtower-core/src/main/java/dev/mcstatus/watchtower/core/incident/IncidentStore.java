package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.List;

public interface IncidentStore {

    /** Writes one incident. Returns its id. Same file IncidentWriter.write produces. */
    String write(JsonObject incident, int maxFiles) throws IOException;

    /**
     * Newest first, at most {@code limit} summaries. A {@code limit} of zero or less returns an empty list on
     * every adapter; pass {@link Integer#MAX_VALUE} for "everything".
     */
    List<JsonObject> listSummaries(int limit) throws IOException;

    /** Null when the id is blank or the file is absent. */
    JsonObject load(String id) throws IOException;

    void trim(int maxFiles) throws IOException;

    void flush() throws IOException;

    void close() throws IOException;
}
