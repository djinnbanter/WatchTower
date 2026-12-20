package dev.mcstatus.watchtower.core.audit;

import java.io.IOException;
import java.util.List;

public interface AuditStore {
    /**
     * A null event is ignored. A write failure is ignored. The one exception: a SQLite store already handed over to
     * memory throws {@code StorageStoppedException}, as the other five stores do after the switch (Ruling 46).
     */
    void append(AuditEvent event) throws IOException;

    /** Newest first. limit <= 0 means all. A missing file or a read failure is an empty list. */
    List<AuditEvent> recent(int limit);

    void flush() throws IOException;

    void close() throws IOException;
}
