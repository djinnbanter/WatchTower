package dev.mcstatus.watchtower.core.audit;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Persists audit rows through {@link AuditLog}. */
public final class JsonAuditStore implements AuditStore {

    private final Path auditPath;

    public JsonAuditStore(Path auditPath) {
        this.auditPath = Objects.requireNonNull(auditPath, "auditPath");
    }

    @Override
    public void append(AuditEvent event) {
        AuditLog.append(auditPath, event);
    }

    @Override
    public List<AuditEvent> recent(int limit) {
        return AuditLog.read(auditPath, limit);
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }
}
