package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D-70: the wait is 12 s with the real timing, which is longer than the 5 s heartbeat. A second container with
 * the same PID (the Linux container case) must see one beat change before it may take the lock.
 */
class SqliteLockFileWaitTest {

    private static final SqliteLockFile.Timing REAL = SqliteLockFile.Timing.DEFAULT;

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
            pauses++;
            if (onPause != null) {
                onPause.run();
            }
            now += ms;
        }
    }

    private static void writeSamePid(Path lock, long beat) throws Exception {
        Files.writeString(lock, new SqliteLockFile.Line(ProcessHandle.current().pid(), "00000000deadbeef", beat)
                .format());
    }

    @Test
    void realWaitIsLongerThanTheHeartbeat() {
        assertEquals(12_000L, REAL.waitMaxMs());
        assertEquals(5_000L, REAL.beatEveryMs());
        assertTrue(REAL.waitMaxMs() > REAL.beatEveryMs() * 2, "at least two beats fit in the wait");
    }

    @Test
    void samePidFreshBeatThatNeverChangesWaitsTheFullTwelveSecondsThenAcquires(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        writeSamePid(lock, fake.now);
        long start = fake.now;
        SqliteLockFile f = SqliteLockFile.tryAcquire(lock, REAL, fake, fake);
        assertNotNull(f);
        f.close();
        assertEquals(12, fake.pauses, "12 pauses of 1 s, not 2 s");
        assertEquals(12_000L, fake.now - start, "waited 12 s of fake time");
    }

    @Test
    void samePidBeatRewrittenDuringTheWaitIsRefused(@TempDir Path dir) throws Exception {
        Path lock = dir.resolve("l");
        FakeTime fake = new FakeTime();
        writeSamePid(lock, fake.now);
        fake.onPause = () -> {
            if (fake.pauses == 5) {
                try {
                    writeSamePid(lock, fake.now + 5_000);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        SqliteLockFile f = SqliteLockFile.tryAcquire(lock, REAL, fake, fake);
        assertNull(f, "a beat inside the wait means a second holder");
        assertEquals(5, fake.pauses, "refused as soon as the beat moved, a few seconds in");
    }
}
