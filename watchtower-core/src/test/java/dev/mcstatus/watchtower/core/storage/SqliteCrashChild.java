package dev.mcstatus.watchtower.core.storage;

import java.nio.file.Path;

/**
 * Child JVM for {@link SqliteCrashTest}. Args: {@code <serverDir> <rowCount>}. Opens the engine, saves
 * rows through the real writer waiting for each commit, prints {@code COMMITTED <n>} after each, then
 * blocks until the parent kills it.
 */
public final class SqliteCrashChild {

    private static final long EPOCH_BASE = 1_700_000_000L;

    private SqliteCrashChild() {
    }

    public static void main(String[] args) throws Exception {
        Path serverDir = Path.of(args[0]);
        int rowCount = Integer.parseInt(args[1]);
        SqliteOpenRequest request = SqliteOpenRequest.defaults(serverDir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
        StorageOpenResult res = SqliteEngine.open(request);
        if (!res.isOpen()) {
            System.err.println("child could not open the engine: " + res.message());
            System.exit(2);
        }
        SqliteEngine engine = res.engine();
        SqliteWriter writer = new SqliteWriter(engine.connection(), engine.driver());
        engine.attachWriter(writer);
        writer.start();
        for (int i = 1; i <= rowCount; i++) {
            writer.enqueueLive(1, EPOCH_BASE + i, i);
            writer.submitAndWait();
            System.out.println("COMMITTED " + i);
            System.out.flush();
        }
        Thread.sleep(Long.MAX_VALUE);
    }
}
