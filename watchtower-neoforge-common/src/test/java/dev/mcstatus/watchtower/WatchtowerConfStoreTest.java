package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WatchtowerConfStoreTest {

    @TempDir
    Path dir;

    /** A clock the test moves by hand. */
    static final class FakeClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-02T10:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static ConfKey key(String name) {
        return new ConfKey(name, ConfKey.Type.STRING, "", null, null, false, false, "test key", null);
    }

    private Path conf() {
        return dir.resolve("watchtower.conf");
    }

    private void put(String text) throws IOException {
        Files.writeString(conf(), text, StandardCharsets.UTF_8);
    }

    private static String raw(WatchtowerConfStore s, String k) {
        return s.current().raw(k).orElse(null);
    }

    @Test
    void handEditSeen() throws Exception {
        put("FOO=one\n");
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        assertEquals("one", raw(s, "FOO"));
        put("FOO=two-longer\n");
        clock.advance(Duration.ofMillis(1100));
        assertEquals("two-longer", raw(s, "FOO"));
    }

    @Test
    void handEditSameLengthSeenByMtime() throws Exception {
        put("FOO=one\n");
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        assertEquals("one", raw(s, "FOO"));
        java.nio.file.attribute.FileTime old = Files.getLastModifiedTime(conf());
        put("FOO=two\n");
        Files.setLastModifiedTime(conf(), java.nio.file.attribute.FileTime.fromMillis(old.toMillis() + 5000));
        clock.advance(Duration.ofMillis(1100));
        assertEquals("two", raw(s, "FOO"));
    }

    @Test
    void deletedConfReadsEmptyAndListenersToldOnce() throws Exception {
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        s.write(Map.of(key("K"), "v"));
        assertEquals("v", raw(s, "K"));
        List<WatchtowerConf> got = new CopyOnWriteArrayList<>();
        s.onChange(got::add);
        Files.delete(conf());
        for (int i = 0; i < 4; i++) {
            clock.advance(Duration.ofMillis(1100));
            assertEquals(null, raw(s, "K"));
        }
        assertEquals(1, got.size());
        assertTrue(got.get(0).present().isEmpty());
        put("K=back\n");
        clock.advance(Duration.ofMillis(1100));
        assertEquals("back", raw(s, "K"));
        assertEquals(2, got.size());
    }

    @Test
    void nullFromTransformThrowsAndWritesNothing() throws Exception {
        put("A=1\n");
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        assertThrows(NullPointerException.class, () -> s.update(t -> null));
        assertEquals("A=1\n", Files.readString(conf()));
    }

    @Test
    void olderConfNeverFollowsNewer() throws Exception {
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        List<String> seen = new CopyOnWriteArrayList<>();
        s.onChange(c -> seen.add(c.raw("K").orElse("?")));
        CountDownLatch firstSwapped = new CountDownLatch(1);
        CountDownLatch letFirstGo = new CountDownLatch(1);
        s.beforeDeliverForTest = gen -> {
            if (gen == 1) {
                firstSwapped.countDown();
                try {
                    letFirstGo.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Thread first = new Thread(() -> {
            try {
                s.write(Map.of(key("K"), "old"));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        first.start();
        assertTrue(firstSwapped.await(5, TimeUnit.SECONDS));
        s.write(Map.of(key("K"), "new"));
        letFirstGo.countDown();
        first.join(5000);
        assertEquals(List.of("new"), seen);
        assertEquals("new", raw(s, "K"));
    }

    @Test
    void noReReadWithinSecond() throws Exception {
        put("FOO=one\n");
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        s.current();
        int before = s.fileReads();
        put("FOO=two-longer\n");
        clock.advance(Duration.ofMillis(500));
        assertEquals("one", raw(s, "FOO"));
        assertEquals(before, s.fileReads());
        clock.advance(Duration.ofMillis(600));
        assertEquals("two-longer", raw(s, "FOO"));
        assertEquals(before + 1, s.fileReads());
    }

    @Test
    void unchangedFileIsNotReadAgain() throws Exception {
        put("FOO=one\n");
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        s.current();
        int before = s.fileReads();
        clock.advance(Duration.ofSeconds(5));
        s.current();
        assertEquals(before, s.fileReads());
    }

    @Test
    void writeAppliesAllInOneWrite() throws Exception {
        put("A=1\n");
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        Map<ConfKey, String> changes = new LinkedHashMap<>();
        changes.put(key("A"), "2");
        changes.put(key("B"), "3");
        changes.put(key("C"), "4");
        AtomicInteger moves = new AtomicInteger();
        WatchtowerConfWriter.afterTempWrittenForTest = moves::incrementAndGet;
        try {
            s.write(changes);
        } finally {
            WatchtowerConfWriter.afterTempWrittenForTest = null;
        }
        assertEquals(1, moves.get());
        assertEquals("A=2\nB=3\nC=4\n", Files.readString(conf()));
        assertEquals("3", raw(s, "B"));
    }

    @Test
    void concurrentWritesBothKept() throws Exception {
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        CountDownLatch go = new CountDownLatch(1);
        Thread[] ts = new Thread[2];
        for (int i = 0; i < 2; i++) {
            String name = i == 0 ? "ONE" : "TWO";
            ts[i] = new Thread(() -> {
                try {
                    go.await();
                    for (int n = 0; n < 20; n++) {
                        s.write(Map.of(key(name), String.valueOf(n)));
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) {
            t.join();
        }
        clock.advance(Duration.ofSeconds(2));
        assertEquals("19", raw(s, "ONE"));
        assertEquals("19", raw(s, "TWO"));
        WatchtowerConf onDisk = WatchtowerConf.read(conf());
        assertEquals("19", onDisk.raw("ONE").orElse(null));
        assertEquals("19", onDisk.raw("TWO").orElse(null));
    }

    @Test
    void storeWriteExcludesSettingsPost() throws Exception {
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            synchronized (WatchtowerConfWriter.CONF_LOCK) {
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        holder.start();
        assertTrue(held.await(5, TimeUnit.SECONDS));
        AtomicBoolean done = new AtomicBoolean();
        Thread writer = new Thread(() -> {
            try {
                s.write(Map.of(key("X"), "1"));
                done.set(true);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        writer.start();
        Thread.sleep(300);
        assertFalse(done.get(), "write must wait for CONF_LOCK");
        assertFalse(Files.exists(conf()));
        release.countDown();
        writer.join(5000);
        holder.join(5000);
        assertTrue(done.get());
        assertEquals("1", raw(s, "X"));
    }

    @Test
    void updateSkipsWriteWhenUnchanged() throws Exception {
        put("A=1\n");
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        AtomicInteger moves = new AtomicInteger();
        WatchtowerConfWriter.afterTempWrittenForTest = moves::incrementAndGet;
        try {
            s.update(t -> t);
            s.write(Map.of(key("A"), "1"));
        } finally {
            WatchtowerConfWriter.afterTempWrittenForTest = null;
        }
        assertEquals(0, moves.get());
    }

    @Test
    void updateMissingFileStartsFromEmptyText() throws Exception {
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        List<String> seen = new CopyOnWriteArrayList<>();
        s.update(t -> {
            seen.add(t);
            return "Z=9\n";
        });
        assertEquals(List.of(""), seen);
        assertEquals("9", raw(s, "Z"));
    }

    @Test
    void listenerCalledAfterWrite() throws Exception {
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        List<String> got = new CopyOnWriteArrayList<>();
        AtomicBoolean heldDuringCall = new AtomicBoolean();
        s.onChange(c -> {
            got.add(c.raw("K").orElse("?"));
            heldDuringCall.set(Thread.holdsLock(WatchtowerConfWriter.CONF_LOCK));
        });
        s.write(Map.of(key("K"), "v"));
        assertEquals(List.of("v"), got);
        assertFalse(heldDuringCall.get(), "listeners run outside the lock");
    }

    @Test
    void listenerCalledAfterHandEdit() throws Exception {
        put("K=a\n");
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        List<String> got = new CopyOnWriteArrayList<>();
        s.onChange(c -> got.add(c.raw("K").orElse("?")));
        s.current();
        put("K=bb\n");
        clock.advance(Duration.ofMillis(1100));
        s.current();
        assertEquals(List.of("bb"), got);
    }

    @Test
    void closedListenerIsNotCalled() throws Exception {
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        AtomicInteger n = new AtomicInteger();
        WatchtowerConfStore.Registration h = s.onChange(c -> n.incrementAndGet());
        h.close();
        s.write(Map.of(key("K"), "v"));
        assertEquals(0, n.get());
    }

    @Test
    void listenerThrowingDoesNotStopOthers() throws Exception {
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        AtomicInteger n = new AtomicInteger();
        s.onChange(c -> {
            throw new IllegalStateException("boom");
        });
        s.onChange(c -> n.incrementAndGet());
        s.write(Map.of(key("K"), "v"));
        assertEquals(1, n.get());
        assertEquals("v", raw(s, "K"));
    }

    @Test
    void refusedValueWritesNothing() throws Exception {
        put("A=1\r\n# note\r\n");
        byte[] before = Files.readAllBytes(conf());
        FakeClock clock = new FakeClock();
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), clock);
        WatchtowerConf cur = s.current();
        AtomicInteger calls = new AtomicInteger();
        s.onChange(c -> calls.incrementAndGet());
        assertThrows(WatchtowerConfWriter.ConfValueRefused.class,
                () -> s.write(Map.of(key("A"), "x\ny")));
        assertThrows(WatchtowerConfWriter.ConfValueRefused.class,
                () -> s.update(t -> WatchtowerConfWriter.upsertLine(t, "A", "x\ry")));
        assertEquals(java.util.Arrays.toString(before), java.util.Arrays.toString(Files.readAllBytes(conf())));
        clock.advance(Duration.ofMillis(1100));
        assertSame(cur, s.current());
        assertEquals(0, calls.get());
    }

    @Test
    void forServerDirReturnsSameStorePerPath() throws Exception {
        Path a = Files.createDirectories(dir.resolve("a"));
        Path b = Files.createDirectories(dir.resolve("b"));
        WatchtowerConfStore sa = WatchtowerConfStore.forServerDir(a);
        assertSame(sa, WatchtowerConfStore.forServerDir(a));
        assertSame(sa, WatchtowerConfStore.forServerDir(a.resolve("sub").resolve("..")));
        assertNotSame(sa, WatchtowerConfStore.forServerDir(b));
    }

    @Test
    void firstTimeConfIsOwnerOnly() throws Exception {
        assumeTrue(Files.getFileAttributeView(dir, PosixFileAttributeView.class) != null);
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        s.write(Map.of(key("A"), "1"));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(conf()));
    }

    @Test
    void existingConfModeKept() throws Exception {
        assumeTrue(Files.getFileAttributeView(dir, PosixFileAttributeView.class) != null);
        put("A=1\n");
        Set<PosixFilePermission> mode = PosixFilePermissions.fromString("rw-r-----");
        Files.setPosixFilePermissions(conf(), mode);
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        s.write(Map.of(key("A"), "2"));
        assertEquals(mode, Files.getPosixFilePermissions(conf()));
    }

    @Test
    void firstPasswordFileUntouched() throws Exception {
        Path wt = Files.createDirectories(dir.resolve("watchtower"));
        Path pw = wt.resolve("first-password.txt");
        Files.writeString(pw, "secret-pass\n");
        long mtime = Files.getLastModifiedTime(pw).toMillis();
        WatchtowerConfStore s = WatchtowerConfStore.forServerDir(dir);
        s.write(Map.of(key("A"), "1"));
        s.update(t -> t + "B=2\n");
        assertEquals("secret-pass\n", Files.readString(pw));
        assertEquals(mtime, Files.getLastModifiedTime(pw).toMillis());
        assertTrue(Files.isRegularFile(wt.resolve("watchtower.conf")));
    }

    @Test
    void updateReadsTheFileOnce() throws Exception {
        put("A=1\n");
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        int before = s.fileReads();
        s.update(t -> t + "B=2\n");
        assertEquals(before + 1, s.fileReads());
    }

    @Test
    void aNestedNewerDeliveryIsNeverFollowedByAnOlderConf() throws Exception {
        put("K=0\n");
        WatchtowerConfStore s = new WatchtowerConfStore(conf(), new FakeClock());
        List<String> second = new CopyOnWriteArrayList<>();
        AtomicBoolean nested = new AtomicBoolean();
        s.onChange(c -> {
            if (nested.compareAndSet(false, true)) {
                try {
                    put("K=22\n");
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                s.currentFresh();
            }
        });
        s.onChange(c -> second.add(c.raw("K").orElse("?")));
        put("K=1111\n");
        s.currentFresh();
        assertEquals(List.of("22"), second, "the second listener never sees the older conf after the newer one");
    }
}
