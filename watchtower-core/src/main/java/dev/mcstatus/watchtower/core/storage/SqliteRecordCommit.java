package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.util.ServerThread;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** The one save path for the SQLite record stores: run the callable on the writer thread and wait for it. */
public final class SqliteRecordCommit {

    private static final Logger LOG = Logger.getLogger(SqliteRecordCommit.class.getName());
    private static final long STARTED_GRACE_MS = 10_000L;
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private SqliteRecordCommit() {
    }

    /**
     * Blocks the caller until the writer commits. A job still queued at the writer's submit timeout is
     * cancelled and this throws {@link StorageBusyException}. The callable must reach the database only
     * through {@link SqliteWriter#connectionOnWriter()}.
     * The DAO throws only SQLException; java.sql stays inside core/storage.
     */
    public static <T> T commit(SqliteWriter writer, String what, IoCallable<T> onWriter) throws IOException {
        if (writer.onWriterThread()) {
            throw new IllegalStateException("record save from the writer thread");
        }
        warnOnServerThread(what);
        WriterJob<T> job = writer.submitJob(onWriter::call);
        return job.await(writer.submitTimeoutMs(), STARTED_GRACE_MS);
    }

    private static void warnOnServerThread(String what) {
        if (ServerThread.isCurrent() && !ServerThreadSaves.allowed()
                && WARNED.add(what)) {
            LOG.log(Level.WARNING,
                    "A " + what + " save ran on the server thread. It waits for the database writer there.",
                    new IllegalStateException(what + " save on the server thread"));
        }
    }
}
