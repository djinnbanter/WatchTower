package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteLockFileHeartbeatTest {

    private static final long FOREIGN_PID = TestPids.deadPid();

    private static final SqliteLockFile.Timing T = new SqliteLockFile.Timing(50, 400, 300, 25);

    private static void writeForeign(Path lock, long beat) throws Exception {
        Files.writeString(lock, new SqliteLockFile.Line(FOREIGN_PID, "00000000deadbeef", beat).format());
    }

    /** Fake time: sleeping moves the clock and counts, so no test depends on machine load. */
    private static final class FakeTime implements SqliteLockFile.Clock, SqliteLockFile.Pause {
        long now = System.currentTimeMillis();
        int pauses;
        Runnable onPause;

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public void sleepMs(long ms) {
            if (onPause != null) {
                onPause.run();
            }
            now += ms;
            pauses++;
        }
    }

    private static SqliteLockFile acquire(Path lock, FakeTime fake) {
        return SqliteLockFile.tryAcquire(lock, T, fake, fake);
    }

    @Test
    void staleBeatIsTakenAtOnce(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        writeForeign(lock, fake.now - 1000);
        SqliteLockFile f = acquire(lock, fake);
        assertNotNull(f);
        f.close();
        assertEquals(0, fake.pauses);
    }

    @Test
    void zeroBeatIsTakenAtOnce(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        writeForeign(lock, 0);
        SqliteLockFile f = acquire(lock, fake);
        assertNotNull(f);
        f.close();
        assertEquals(0, fake.pauses);
    }

    @Test
    void emptyOrGarbageIsTakenAtOnce(@TempDir Path dir) throws Exception {
        for (String text : new String[] {"", "nonsense"}) {
            Path lock = dir.resolve("l" + text.length());
            Files.writeString(lock, text);
            FakeTime fake = new FakeTime();
            SqliteLockFile f = acquire(lock, fake);
            assertNotNull(f, "text '" + text + "'");
            f.close();
            assertEquals(0, fake.pauses, "text '" + text + "'");
        }
    }

    @Test
    void freshForeignBeatThatStopsIsTaken(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        writeForeign(lock, fake.now);
        SqliteLockFile f = acquire(lock, fake);
        assertNotNull(f);
        f.close();
        assertEquals(T.waitMaxMs() / T.pollMs(), fake.pauses);
    }

    @Test
    void freshForeignBeatThatKeepsChangingIsRefused(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        writeForeign(lock, fake.now);
        fake.onPause = () -> {
            try {
                writeForeign(lock, fake.now + 1);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        SqliteLockFile f = acquire(lock, fake);
        assertNull(f);
        assertEquals(1, fake.pauses);
        assertNotNull(SqliteLockFile.Line.parse(Files.readString(lock)), "we did not truncate the foreign line");
    }

    @Test
    void freshForeignBeatThatKeepsChangingIsRefusedWithRealClock(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        writeForeign(lock, System.currentTimeMillis());
        long[] beat = {System.currentTimeMillis()};
        SqliteLockFile.Pause rewriteThenSleep = ms -> {
            try {
                writeForeign(lock, ++beat[0]);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            Thread.sleep(ms);
        };
        SqliteLockFile f = SqliteLockFile.tryAcquire(lock, T, System::currentTimeMillis, rewriteThenSleep);
        assertNull(f);
        assertNotNull(SqliteLockFile.Line.parse(Files.readString(lock)), "we did not truncate the foreign line");
    }

    @Test
    void holderRewritesBeat(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        SqliteLockFile f = SqliteLockFile.tryAcquire(lock, T);
        assertNotNull(f);
        try {
            SqliteLockFile.Line first = SqliteLockFile.Line.parse(Files.readString(lock));
            Thread.sleep(200);
            SqliteLockFile.Line second = SqliteLockFile.Line.parse(Files.readString(lock));
            assertNotNull(first);
            assertNotNull(second);
            assertTrue(second.beat() > first.beat());
            assertEquals(ProcessHandle.current().pid(), second.pid());
            assertTrue(second.boot().matches("[0-9a-f]{16}"));
            assertEquals(f.boot(), second.boot());
        } finally {
            f.close();
        }
    }

    @Test
    void closeWritesZeroBeatAndStopsThread(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        SqliteLockFile f = SqliteLockFile.tryAcquire(lock, T);
        assertNotNull(f);
        f.close();
        assertEquals(0L, SqliteLockFile.Line.parse(Files.readString(lock)).beat());
        long deadline = System.currentTimeMillis() + 500;
        boolean alive = true;
        while (alive && System.currentTimeMillis() < deadline) {
            alive = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch(t -> t.isAlive() && "watchtower-storage-lock".equals(t.getName()));
            if (alive) {
                Thread.sleep(25);
            }
        }
        assertTrue(!alive, "heartbeat thread still running");
    }

    @Test
    void eachAcquireHasANewBoot(@TempDir Path dir) {
        Path lock = dir.resolve("l");
        SqliteLockFile a = SqliteLockFile.tryAcquire(lock, T);
        String bootA = a.boot();
        a.close();
        SqliteLockFile b = SqliteLockFile.tryAcquire(lock, T);
        String bootB = b.boot();
        b.close();
        assertNotEquals(bootA, bootB);
    }

    @Test
    void lineRoundTrips() {
        SqliteLockFile.Line l = new SqliteLockFile.Line(1, "0123456789abcdef", 5);
        assertEquals(l, SqliteLockFile.Line.parse(l.format()));
        assertNull(SqliteLockFile.Line.parse("pid=x"));
        assertNull(SqliteLockFile.Line.parse(""));
    }
}
