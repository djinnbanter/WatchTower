package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * What Settings > Storage reads about one world besides its stores: the last move between engines, the files an
 * import skipped, and whether the database can run here. It belongs to one {@link StorageHandle}
 * ({@link StorageHandle#facts()}) and goes with it, so a new open starts with a clean set.
 */
public final class StorageFacts {

    /** The last move between engines, as the storage panel shows it. */
    public record LastMove(String kind, Instant at, boolean ok, String message) {
    }

    /** Whether the database can run on this server. {@code reason} is one plain sentence when it cannot, else null. */
    public record Availability(boolean available, String reason) {
    }

    /** What the answer is when nobody gave this world a way to check. */
    static final String COULD_NOT_CHECK = "WatchTower could not check whether the database can run here.";

    private final StorageHandle handle;
    private volatile LastMove lastExport;
    private volatile Availability availability;
    private volatile Function<WatchtowerConf, Availability> probe;

    StorageFacts(StorageHandle handle) {
        this.handle = handle;
    }

    /** The export this session made, kept in memory because the JSON engine has no meta table. */
    public void lastExport(LastMove move) {
        this.lastExport = move;
    }

    public LastMove lastExport() {
        return lastExport;
    }

    /**
     * The last move. On SQLite it is the import that filled this database (a start without a finish is not shown);
     * on JSON it is the export this session made. Reads meta through the open engine's writer.
     */
    public Optional<LastMove> lastMove() {
        SqliteEngine held = handle.sqliteEngine();
        if (held == null) {
            return Optional.ofNullable(lastExport);
        }
        try {
            SqliteWriter writer = held.writer();
            String done = writer == null ? null : writer.readMeta(StorageImport.META_DONE);
            if (done == null || done.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new LastMove("import", Instant.parse(done.strip()), true, ""));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Files the import could not read and left in place. Empty on JSON or when nothing was skipped. */
    public List<StorageImport.Skipped> importSkipped() {
        SqliteEngine held = handle.sqliteEngine();
        if (held == null) {
            return List.of();
        }
        try {
            SqliteWriter writer = held.writer();
            return writer == null ? List.of() : StorageImport.parseSkipped(writer.readMeta(StorageImport.META_SKIPPED));
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** What the open that made this handle gives to answer {@link #availability}. Null clears it. */
    public void probe(Function<WatchtowerConf, Availability> probe) {
        this.probe = probe;
        this.availability = null;
    }

    /** Forgets the kept answer, so the next {@link #availability} checks again. */
    public void clearAvailability() {
        this.availability = null;
    }

    /**
     * Can the database run here? Yes at once when an engine is open. Otherwise the probe of the last open runs
     * (it touches no database file) and its answer is kept. {@code conf} is the conf the caller already parsed, or
     * null; a caller that holds the conf lock passes it so the probe never reads the conf store under that lock.
     */
    public Availability availability(WatchtowerConf conf) {
        Availability known = availability;
        if (known != null) {
            return known;
        }
        Availability found;
        if (handle.sqliteEngine() != null) {
            found = new Availability(true, null);
        } else {
            Function<WatchtowerConf, Availability> p = probe;
            found = p == null ? new Availability(false, COULD_NOT_CHECK) : p.apply(conf);
        }
        availability = found;
        return found;
    }
}
