package dev.mcstatus.watchtower.core.collect;

import java.io.IOException;

/** Reads and writes {@code snapshot.json} and {@code platform.json} under a Watchtower directory. */
public interface SnapshotStore {

    /** {@code name} is {@code snapshot} or {@code platform}. Any other name throws {@link IllegalArgumentException}. */
    void write(String name, String text) throws IOException;

    /** Exact file text, or null when the file is absent. */
    String read(String name) throws IOException;

    /**
     * When the document was last saved, in epoch milliseconds, or -1 when it is absent. The file store reports the
     * file's modified time; the other adapters report the commit time. An unknown name throws
     * {@link IllegalArgumentException}.
     */
    long savedAtMs(String name) throws IOException;

    void flush() throws IOException;

    void close() throws IOException;
}
