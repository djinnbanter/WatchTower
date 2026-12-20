package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteEngineReleaseTest {

    @TempDir
    Path dir;

    private SqliteOpenRequest req() {
        return SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    @Test
    void releaseKeepsConnectionWhileWriterAlive() throws Exception {
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        SqliteEngine engine = res.engine();
        SqliteWriter writer = new SqliteWriter(engine.connection(), engine.driver());
        engine.attachWriter(writer);
        writer.start();
        CountDownLatch hold = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        try {
            writer.submitJob(() -> {
                started.countDown();
                hold.await();
                return 0;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(writer.finish(200));
            engine.releaseAfterWriter(false);
            assertFalse(StorageTestHooks.connectionClosed(engine));
            StorageOpenResult second = SqliteEngine.open(req());
            try {
                assertTrue(second.isOpen(), String.valueOf(second.message()));
            } finally {
                if (second.engine() != null) {
                    second.engine().close();
                }
            }
        } finally {
            hold.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (writer.writerAlive() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            engine.connection().close();
        }
    }
}
