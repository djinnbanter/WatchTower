package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeFilesTest {

    @TempDir
    Path temp;

    private List<String> names(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void writeReplacesAndLeavesNoTemp() throws Exception {
        Path f = temp.resolve("a.json");
        SafeFiles.write(f, "one".getBytes(StandardCharsets.UTF_8));
        SafeFiles.writeString(f, "two");
        assertEquals("two", Files.readString(f));
        assertEquals(List.of("a.json"), names(temp), "no temp left");
    }

    @Test
    void writeCreatesMissingFolders() throws Exception {
        Path f = temp.resolve("x/y/z.txt");
        SafeFiles.writeString(f, "hi");
        assertEquals("hi", Files.readString(f));
    }

    /** A child JVM dies after the temp is written and before the move: the old file is whole. */
    @Test
    void writeIsWhole() throws Exception {
        Path f = temp.resolve("state.json");
        SafeFiles.writeString(f, "OLD-CONTENT");
        Process p = LockHolderMain.spawn(
                List.of("-Dwatchtower.testBuild=true", "-Dwatchtower.fault.killDuringWrite=true"),
                "killwrite", f.toString(), "NEW-CONTENT");
        assertTrue(p.waitFor(30, TimeUnit.SECONDS), "child finished");
        assertTrue(p.exitValue() != 0, "child was killed, exit " + p.exitValue());
        assertEquals("OLD-CONTENT", Files.readString(f));
        SafeFiles.writeString(f, "NEXT");
        assertEquals("NEXT", Files.readString(f));
    }

    @Test
    void faultIsIgnoredWithoutTestBuild() throws Exception {
        Path f = temp.resolve("state.json");
        Process p = LockHolderMain.spawn(List.of("-Dwatchtower.fault.killDuringWrite=true"),
                "killwrite", f.toString(), "DONE");
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue());
        assertEquals("DONE", Files.readString(f));
    }

    @Test
    void noAtomicMoveUsesReplace() throws Exception {
        Path from = temp.resolve("from.tmp");
        Path to = temp.resolve("to.json");
        Files.writeString(from, "new");
        Files.writeString(to, "old");
        List<List<CopyOption>> calls = new ArrayList<>();
        SafeFiles.FileMover fake = (a, b, opts) -> {
            calls.add(List.of(opts));
            if (List.of(opts).contains(StandardCopyOption.ATOMIC_MOVE)) {
                throw new AtomicMoveNotSupportedException(a.toString(), b.toString(), "fake share");
            }
            Files.move(a, b, opts);
        };
        SafeFiles.move(from, to, Durability.SYNC, fake);
        assertEquals("new", Files.readString(to));
        assertFalse(Files.exists(from));
        assertEquals(2, calls.size());
        assertTrue(calls.get(0).contains(StandardCopyOption.ATOMIC_MOVE));
        assertEquals(List.of(StandardCopyOption.REPLACE_EXISTING), calls.get(1));
    }

    @Test
    void ownerOnlyKeepsRwOnlyOwner() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                temp.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "ownerOnly needs a POSIX filesystem; skipped on this one");
        Path f = temp.resolve("logins.json");
        Files.writeString(f, "old");
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r--r--"));
        SafeFiles.write(f, "secret".getBytes(StandardCharsets.UTF_8), Durability.SYNC, true);
        assertEquals("secret", Files.readString(f));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
        Path g = temp.resolve("fresh.key");
        SafeFiles.writeString(g, "k", Durability.SYNC, true);
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(g)));
        assertEquals(List.of("fresh.key", "logins.json"), names(temp), "no temp left");
    }

    @Test
    void readOnlyFolderNoTemp() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse("root".equals(System.getProperty("user.name")),
                "running as root: folder permissions are not enforced, so the folder cannot be made read-only");
        Path dir = Files.createDirectory(temp.resolve("locked"));
        Path f = dir.resolve("conf.json");
        Runnable restore = denyCreate(dir);
        try {
            IOException e = assertThrows(IOException.class, () -> SafeFiles.writeString(f, "x"));
            assertTrue(e.getMessage().contains(dir.toString()), "names the folder: " + e.getMessage());
        } finally {
            restore.run();
        }
        assertEquals(List.of(), names(dir), "no temp, no target");
    }

    /** Makes new files in dir fail and returns the undo. Fails the test if the OS did not honour it. */
    private Runnable denyCreate(Path dir) throws IOException {
        Runnable undo;
        AclFileAttributeView acl = Files.getFileAttributeView(dir, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> before = acl.getAcl();
            List<AclEntry> after = new ArrayList<>(before);
            after.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY)
                    .setPrincipal(Files.getOwner(dir))
                    .setPermissions(AclEntryPermission.ADD_FILE, AclEntryPermission.ADD_SUBDIRECTORY).build());
            acl.setAcl(after);
            undo = () -> {
                try {
                    acl.setAcl(before);
                } catch (IOException ignored) {
                    // temp folder cleanup would report it
                }
            };
        } else {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"));
            undo = () -> {
                try {
                    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
                } catch (IOException ignored) {
                    // same
                }
            };
        }
        try {
            Files.createFile(dir.resolve("probe"));
            Files.delete(dir.resolve("probe"));
            undo.run();
            throw new AssertionError("this OS or user ignores the read-only folder (running as root?)");
        } catch (AccessDeniedException expected) {
            return undo;
        }
    }

    @Test
    void staleTempCleaned() throws Exception {
        Path f = temp.resolve("ops-cache.json");
        Path stale = temp.resolve(".ops-cache.json.123-0123456789ab.tmp");
        Path fresh = temp.resolve(".ops-cache.json.456-0123456789ab.tmp");
        for (Path p : List.of(stale, fresh)) {
            Files.writeString(p, "junk");
        }
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
        SafeFiles.writeString(f, "whole");
        assertFalse(Files.exists(stale), "old temp of this target removed");
        assertTrue(Files.exists(fresh), "young temp kept");
        assertEquals("whole", Files.readString(f));
    }

    /** R50 final review I1: the sweep covers every SafeFiles temp in the folder, not only the file being written. */
    @Test
    void staleSweepCoversEveryTargetInTheFolder() throws Exception {
        FileTime old = FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS));
        Path staleOther = temp.resolve(".dashboard-auth.json.123-0123456789ab.tmp");
        Path staleDotted = temp.resolve(".ops-cache.json.bak.123-0123456789ab.tmp");
        Path freshOther = temp.resolve(".dashboard-auth.json.456-0123456789ab.tmp");
        Path unrelated = temp.resolve("download.tmp");
        Path hiddenTmp = temp.resolve(".editor-swap.tmp");
        Path shortToken = temp.resolve(".state.json.123-abcd.tmp");
        Path realFile = temp.resolve("dashboard-auth.json");
        for (Path p : List.of(staleOther, staleDotted, freshOther, unrelated, hiddenTmp, shortToken, realFile)) {
            Files.writeString(p, "keep or remove");
        }
        for (Path p : List.of(staleOther, staleDotted, unrelated, hiddenTmp, shortToken, realFile)) {
            Files.setLastModifiedTime(p, old);
        }
        SafeFiles.writeString(temp.resolve("snapshot.json"), "whole");
        assertFalse(Files.exists(staleOther), "stale temp of another target removed");
        assertFalse(Files.exists(staleDotted), "stale temp of a target with a dot in its name removed");
        assertTrue(Files.exists(freshOther), "a young temp may belong to a writer that is still going: kept");
        assertTrue(Files.exists(unrelated), "an unrelated .tmp file is not ours");
        assertTrue(Files.exists(hiddenTmp), "a hidden .tmp without our token shape is not ours");
        assertTrue(Files.exists(shortToken), "a token that is not pid-and-12-hex is not ours");
        assertTrue(Files.exists(realFile), "a real file is never touched");
    }

    @Test
    void staleSweepRunsOncePerTenMinutesPerFolder() throws Exception {
        long[] now = {1_000_000L};
        SafeFiles.resetSweepsWith(() -> now[0]);
        try {
            Path f = temp.resolve("ops-cache.json");
            Path stale = temp.resolve(".ops-cache.json.123-0123456789ab.tmp");
            SafeFiles.writeString(f, "first");
            Files.writeString(stale, "junk");
            Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));

            now[0] += 9 * 60_000L;
            SafeFiles.writeString(f, "second");
            assertTrue(Files.exists(stale), "no sweep inside ten minutes");

            now[0] += 2 * 60_000L;
            SafeFiles.writeString(f, "third");
            assertFalse(Files.exists(stale), "swept once ten minutes passed");

            Path other = temp.resolve("sub");
            Files.createDirectories(other);
            Path otherStale = other.resolve(".x.json.1-0123456789ab.tmp");
            Files.writeString(otherStale, "junk");
            Files.setLastModifiedTime(otherStale, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
            SafeFiles.writeString(other.resolve("x.json"), "a");
            assertFalse(Files.exists(otherStale), "each folder has its own clock");
        } finally {
            SafeFiles.resetSweepsWith(System::currentTimeMillis);
        }
    }

    @Test
    void moveNoReplaceRefusesAnExistingTarget() throws Exception {
        Path from = temp.resolve("a.jar");
        Path to = temp.resolve("a.jar.disabled");
        Files.writeString(from, "new");
        Files.writeString(to, "old");
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> SafeFiles.moveNoReplace(from, to));
        assertEquals("old", Files.readString(to));
        assertEquals("new", Files.readString(from));
        Files.delete(to);
        SafeFiles.moveNoReplace(from, to);
        assertEquals("new", Files.readString(to));
        assertFalse(Files.exists(from));
    }

    @Test
    void jsonTrailingNewline() throws Exception {
        Path f = temp.resolve("x.json");
        JsonObject o = new JsonObject();
        o.addProperty("a", 1);
        o.add("skipped", JsonNull.INSTANCE);
        SafeFiles.writeJson(f, o);
        String s = Files.readString(f);
        assertTrue(s.endsWith("}\n"), "ends with one newline: " + s);
        assertFalse(s.endsWith("\n\n"), "only one newline");
        assertTrue(s.contains("\n  \"a\": 1"), "pretty: " + s);
        assertFalse(s.contains("skipped"), "nulls stay out, as JsonOpsStore writes");
    }

    @Test
    void appendAddsExactTextAndCreates() throws Exception {
        Path f = temp.resolve("logs/audit.log");
        SafeFiles.append(f, "one\n");
        SafeFiles.append(f, "two\n");
        assertEquals("one\ntwo\n", Files.readString(f));
        assertEquals(List.of("audit.log"), names(f.getParent()));
    }

    @Test
    void writeStreamIsWholeOrNothing() throws Exception {
        Path f = temp.resolve("pack.zip");
        SafeFiles.writeString(f, "OLD");
        assertThrows(IOException.class, () -> SafeFiles.writeStream(f, out -> {
            out.write("half".getBytes(StandardCharsets.UTF_8));
            throw new IOException("boom");
        }));
        assertEquals("OLD", Files.readString(f), "failed body leaves the old file");
        assertEquals(List.of("pack.zip"), names(temp), "and no temp");
        SafeFiles.writeStream(f, out -> {
            out.write("fresh".getBytes(StandardCharsets.UTF_8));
            out.close(); // a zip stream closes its target; that must be fine
        });
        assertEquals("fresh", Files.readString(f));
    }

    @Test
    void copyIsWhole() throws Exception {
        Path from = temp.resolve("src.bin");
        Path to = temp.resolve("dst/copy.bin");
        byte[] data = new byte[200_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        Files.write(from, data);
        SafeFiles.copy(from, to);
        assertTrue(Arrays.equals(data, Files.readAllBytes(to)));
        assertEquals(List.of("copy.bin"), names(to.getParent()));
        assertTrue(Files.exists(from), "source stays");
    }

    @Test
    void moveFolder() throws Exception {
        Path from = temp.resolve("pack.new");
        Files.createDirectories(from.resolve("sub"));
        Files.writeString(from.resolve("sub/r.txt"), "rule");
        Path to = temp.resolve("pack");
        SafeFiles.move(from, to);
        assertEquals("rule", Files.readString(to.resolve("sub/r.txt")));
        assertFalse(Files.exists(from));
    }

    @Test
    void moveFileReplacesTarget() throws Exception {
        Path from = temp.resolve("a.tmp");
        Path to = temp.resolve("sub/a.json");
        Files.createDirectories(to.getParent());
        Files.writeString(to, "old");
        Files.writeString(from, "new");
        SafeFiles.move(from, to);
        assertEquals("new", Files.readString(to));
    }

    @Test
    void noSyncStillWholeAndMoves() throws Exception {
        Path f = temp.resolve("cache.json");
        SafeFiles.write(f, "v1".getBytes(StandardCharsets.UTF_8), Durability.NO_SYNC);
        SafeFiles.writeString(f, "v2", Durability.NO_SYNC);
        JsonObject o = new JsonObject();
        o.addProperty("k", "v");
        SafeFiles.writeJson(temp.resolve("c2.json"), o, Durability.NO_SYNC);
        SafeFiles.writeStream(temp.resolve("c3"), (OutputStream out) -> out.write(1), Durability.NO_SYNC);
        assertEquals("v2", Files.readString(f));
        assertEquals(List.of("c2.json", "c3", "cache.json"), names(temp));
    }

    @Test
    void noSyncSkipsTheFsync() throws Exception {
        Path f = temp.resolve("cache.json");
        int before = SafeFiles.forceCalls();
        SafeFiles.write(f, "A".getBytes(StandardCharsets.UTF_8), Durability.NO_SYNC);
        assertEquals(before, SafeFiles.forceCalls(), "NO_SYNC forces nothing");
        SafeFiles.write(f, "B".getBytes(StandardCharsets.UTF_8));
        assertTrue(SafeFiles.forceCalls() > before, "SYNC forces the temp file");
        assertEquals("B", Files.readString(f));
    }

    private static void withKillFault(String value, Runnable body) {
        String oldFlag = System.getProperty("watchtower.testBuild");
        String oldFault = System.getProperty("watchtower.fault.killDuringWrite");
        try {
            set("watchtower.testBuild", "true");
            set("watchtower.fault.killDuringWrite", value);
            body.run();
        } finally {
            set("watchtower.testBuild", oldFlag);
            set("watchtower.fault.killDuringWrite", oldFault);
        }
    }

    private static void set(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    /** R50 final review I2: the kill switch takes a file name; {@code true} keeps meaning "any file". */
    @Test
    void killSwitchMatchesTheNamedFileOnly() {
        withKillFault("ops-cache.json", () -> {
            assertTrue(SafeFiles.killsWrite("ops-cache.json"));
            assertFalse(SafeFiles.killsWrite("snapshot.json"));
            assertFalse(SafeFiles.killsWrite("ops-cache.json.bak"));
        });
        withKillFault("true", () -> {
            assertTrue(SafeFiles.killsWrite("ops-cache.json"));
            assertTrue(SafeFiles.killsWrite("snapshot.json"));
        });
        withKillFault(null, () -> assertFalse(SafeFiles.killsWrite("ops-cache.json")));
    }

    @Test
    void killSwitchIgnoredWithoutTestBuild() {
        String oldFlag = System.getProperty("watchtower.testBuild");
        String oldFault = System.getProperty("watchtower.fault.killDuringWrite");
        try {
            System.clearProperty("watchtower.testBuild");
            System.setProperty("watchtower.fault.killDuringWrite", "ops-cache.json");
            assertFalse(SafeFiles.killsWrite("ops-cache.json"));
        } finally {
            set("watchtower.testBuild", oldFlag);
            set("watchtower.fault.killDuringWrite", oldFault);
        }
    }

    @Test
    void killFiresAfterTheTempIsWrittenAndBeforeTheMove() throws Exception {
        Path target = temp.resolve("ops-cache.json");
        Path other = temp.resolve("snapshot.json");
        Files.writeString(target, "old");
        List<String> atKill = new ArrayList<>();
        Runnable original = SafeFiles.killer;
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(SafeFiles.class.getName());
        List<String> logged = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord r) {
                logged.add(r.getLevel() + " " + new java.util.logging.SimpleFormatter().formatMessage(r));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(handler);
        SafeFiles.killer = () -> {
            try {
                atKill.add(Files.readString(target));
                atKill.addAll(names(temp));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        };
        try {
            withKillFault("ops-cache.json", () -> {
                try {
                    SafeFiles.writeString(other, "unaffected");
                    assertTrue(atKill.isEmpty(), "another file's write does not trigger the kill");
                    SafeFiles.writeString(target, "new");
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
        } finally {
            SafeFiles.killer = original;
            log.removeHandler(handler);
        }
        assertEquals("old", atKill.get(0), "target still the old file at the kill");
        assertTrue(atKill.stream().anyMatch(n -> n.startsWith(".ops-cache.json.") && n.endsWith(".tmp")),
                "the temp is already written at the kill: " + atKill);
        assertTrue(logged.stream().anyMatch(l -> l.startsWith("WARNING") && l.contains("ops-cache.json")),
                "one WARN names the target before the halt: " + logged);
    }

    /** POSIX only (the VM runs it): the new file takes the mode it is given, and is owner-only until then. */
    @Test
    void writeStreamKeepingModeAppliesTheModeBeforeTheMove() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                temp.getFileSystem().supportedFileAttributeViews().contains("posix"), "POSIX modes only");
        Path f = temp.resolve("a.toml");
        Files.writeString(f, "old");
        var mode = PosixFilePermissions.fromString("rw-rw-r--");
        SafeFiles.writeStreamKeepingMode(f, out -> out.write("new".getBytes(StandardCharsets.UTF_8)),
                Durability.SYNC, mode);
        assertEquals("new", Files.readString(f));
        assertEquals(mode, Files.getPosixFilePermissions(f));
        assertEquals(List.of("a.toml"), names(temp));
    }

    @Test
    void killWritesTheTargetLineToStderrBeforeTheHalt() throws Exception {
        Path target = temp.resolve("ops-cache.json");
        Files.writeString(target, "old");
        Runnable original = SafeFiles.killer;
        java.io.PrintStream oldErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        List<String> atKill = new ArrayList<>();
        SafeFiles.killer = () -> atKill.add(captured.toString(StandardCharsets.UTF_8));
        // the JUL console handler also writes to stderr; keep it out so only the direct line counts
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(SafeFiles.class.getName());
        boolean parents = log.getUseParentHandlers();
        log.setUseParentHandlers(false);
        System.setErr(new java.io.PrintStream(captured, false, StandardCharsets.UTF_8));
        try {
            withKillFault("ops-cache.json", () -> {
                try {
                    SafeFiles.writeString(target, "new");
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
        } finally {
            System.setErr(oldErr);
            log.setUseParentHandlers(parents);
            SafeFiles.killer = original;
        }
        assertEquals(1, atKill.size());
        assertTrue(atKill.get(0).contains("killDuringWrite") && atKill.get(0).contains("ops-cache.json"),
                "stderr already has the line when the halt runs: " + atKill);
    }

    /** POSIX only (the VM runs it): the replacement keeps the old file's group when it is another group we are in. */
    @Test
    void writeStreamKeepingModeKeepsTheGroup() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                temp.getFileSystem().supportedFileAttributeViews().contains("posix"), "POSIX only");
        Path status = Path.of("/proc/self/status");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isReadable(status), "needs /proc");
        Path f = temp.resolve("b.toml");
        Files.writeString(f, "old");
        int current = (Integer) Files.getAttribute(f, "unix:gid");
        Integer other = null;
        for (String line : Files.readAllLines(status)) {
            if (line.startsWith("Groups:")) {
                for (String g : line.substring(7).trim().split("\\s+")) {
                    if (!g.isEmpty() && Integer.parseInt(g) != current) {
                        other = Integer.parseInt(g);
                    }
                }
            }
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(other != null, "needs a second group for this user");
        Files.setAttribute(f, "unix:gid", other);
        SafeFiles.writeStreamKeepingMode(f, out -> out.write("new".getBytes(StandardCharsets.UTF_8)),
                Durability.SYNC, PosixFilePermissions.fromString("rw-rw-r--"));
        assertEquals("new", Files.readString(f));
        assertEquals(other, Files.getAttribute(f, "unix:gid"));
    }
}
