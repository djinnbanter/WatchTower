package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.http.routes.BackupRestoreProgress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class BackupRestoreProgressTest {

    @Test
    void progressWritesAtMostOncePerSecond() {
        AtomicLong clock = new AtomicLong(1_000);
        List<Integer> writes = new ArrayList<>();
        BackupRestoreProgress progress = new BackupRestoreProgress(clock::get, writes::add);
        for (int i = 0; i < 500; i++) {
            progress.update(i / 5);
            clock.addAndGet(10);
        }
        assertTrue(writes.size() <= 6, "wrote " + writes.size() + " times in 5 s");
        assertEquals(0, writes.get(0));
    }

    @Test
    void updateAfterAFullSecondWritesAgain() {
        AtomicLong clock = new AtomicLong(5_000);
        List<Integer> writes = new ArrayList<>();
        BackupRestoreProgress progress = new BackupRestoreProgress(clock::get, writes::add);
        progress.update(10);
        clock.addAndGet(999);
        progress.update(20);
        assertEquals(List.of(10), writes);
        clock.addAndGet(1);
        progress.update(30);
        assertEquals(List.of(10, 30), writes);
    }
}
