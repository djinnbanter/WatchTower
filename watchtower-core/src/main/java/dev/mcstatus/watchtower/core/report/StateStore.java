package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;

import java.io.IOException;

public interface StateStore {

    /** The whole document. Missing or unparseable reads as {}. */
    JsonObject read() throws IOException;

    /** Replaces the document. Same bytes StateFile.write produces for this object. */
    void write(JsonObject state) throws IOException;

    void flush() throws IOException;

    void close() throws IOException;
}
