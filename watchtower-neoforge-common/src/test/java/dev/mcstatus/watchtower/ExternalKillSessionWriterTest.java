package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One class owns the external-kill session record: boot, heartbeat and clean stop. */
class ExternalKillSessionWriterTest {

    private static final Instant B0 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant T0 = Instant.parse("2026-11-20T11:00:00Z");
    private static final Instant T1 = Instant.parse("2026-11-23T08:00:10Z");
    private static final Instant T2 = Instant.parse("2026-11-23T08:00:45Z");
    private static final Instant T3 = Instant.parse("2026-11-23T08:01:45Z");

    @TempDir
    Path dir;

    @AfterEach
    void forgetRolled() {
        ExternalKillSessionWriter.resetForTests();
    }

    private Path seedOldSession() throws IOException {
        Path statePath = dir.resolve(".watchtower-state.json");
        JsonObject patch = new JsonObject();
        patch.addProperty("boot_at", B0.toString());
        patch.addProperty("last_alive_at", T0.toString());
        patch.addProperty("cgroup_oom_kill", 0);
        StateManager.updateExternalKillSession(statePath, patch);
        return statePath;
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    @Test
    void heartbeatBeforeRollForwardLeavesTheOldSession() throws Exception {
        Path statePath = seedOldSession();
        ExternalKillSessionWriter.heartbeat(statePath, T1, 4);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(B0.toString(), str(s, "boot_at"));
        assertEquals(T0.toString(), str(s, "last_alive_at"));
        assertEquals(0, s.get("cgroup_oom_kill").getAsLong());
    }

    @Test
    void rollForwardThenHeartbeat() throws Exception {
        Path statePath = seedOldSession();
        ExternalKillSessionWriter.rollForward(statePath, T2, 1);
        ExternalKillSessionWriter.heartbeat(statePath, T3, 2);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(T2.toString(), str(s, "boot_at"));
        assertEquals(B0.toString(), str(s, "postmortem_for"));
        assertEquals(T3.toString(), str(s, "last_alive_at"));
        assertEquals(2, s.get("cgroup_oom_kill").getAsLong());
        assertFalse(s.has("clean_stop_at"));
    }

    @Test
    void rollForwardWithNoOldSessionPostmortemsItself() throws Exception {
        Path statePath = dir.resolve("fresh-state.json");
        ExternalKillSessionWriter.rollForward(statePath, T2, 0);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(T2.toString(), str(s, "boot_at"));
        assertEquals(T2.toString(), str(s, "postmortem_for"));
    }

    @Test
    void cleanStopKeepsTheRest() throws Exception {
        Path statePath = seedOldSession();
        ExternalKillSessionWriter.rollForward(statePath, T2, 1);
        ExternalKillSessionWriter.cleanStop(statePath, T3);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(T3.toString(), str(s, "clean_stop_at"));
        assertEquals(T2.toString(), str(s, "boot_at"));
        assertEquals(B0.toString(), str(s, "postmortem_for"));
        assertEquals(T2.toString(), str(s, "last_alive_at"));
        // A poll after the clean stop must not stamp a new heartbeat on the stopped session.
        ExternalKillSessionWriter.heartbeat(statePath, Instant.parse("2026-11-23T09:00:00Z"), 5);
        assertEquals(T2.toString(), str(StateManager.getExternalKillSession(statePath), "last_alive_at"));
    }

    @Test
    void cleanStopBeforeRollForwardLeavesThePreviousBootsRecord() throws Exception {
        Path statePath = seedOldSession();
        ExternalKillSessionWriter.cleanStop(statePath, T1);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertFalse(s.has("clean_stop_at"), "a crash of the previous boot must not look like a clean stop");
        assertEquals(B0.toString(), str(s, "boot_at"));
        assertEquals(T0.toString(), str(s, "last_alive_at"));
    }

    @Test
    void rollForwardEditGivesTheSameRecordOnARedo() throws Exception {
        Path statePath = seedOldSession();
        StateManager.batch(statePath, edit -> {
            ExternalKillSessionWriter.applyRoll(edit, T2, 1);
            ExternalKillSessionWriter.applyRoll(edit, T2, 1);
        });
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(T2.toString(), str(s, "boot_at"));
        assertEquals(B0.toString(), str(s, "postmortem_for"));
    }

    @Test
    void writerTakesNoPathLockOfItsOwn() throws Exception {
        String text = stripComments(Files.readString(findRepoRoot()
                .resolve("watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/ExternalKillSessionWriter.java")));
        assertFalse(text.contains("lockFor"), "StateManager.batch owns the lock and the retry after a storage move");
        assertFalse(text.contains("synchronized"), "StateManager.batch owns the lock and the retry after a storage move");
    }

    private static String stripComments(String java) {
        return java.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    @Test
    void noOtherWriterOfTheRecord() throws Exception {
        Path root = findRepoRoot();
        int writers = 0;
        for (String module : new String[] {"watchtower-neoforge-common", "mods/neoforge-1.21", "mods/neoforge-1.20",
                "watchtower-cli"}) {
            Path src = root.resolve(module).resolve("src/main");
            if (!Files.isDirectory(src)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(src)) {
                for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                    String text = stripComments(Files.readString(p));
                    if (text.contains("updateExternalKillSession")) {
                        assertEquals("ExternalKillSessionWriter.java", p.getFileName().toString(),
                                "only the writer may call updateExternalKillSession: " + p);
                        writers++;
                    }
                }
            }
        }
        assertTrue(writers == 1, "the writer itself must call it");
    }

    /**
     * Core too (T20 fix, group 6-10 M1). Core declares the Edit method and the path-level
     * StateManager/OffsetState shims, so those two files are skipped. The path-level shims have no main
     * caller: only tests seed a record with them (ExternalKillSessionWriterTest, ExternalKillPostmortemRollTest,
     * StateManagerBatchTest, OffsetStateTest), so a main caller anywhere else in core is a second writer.
     */
    @Test
    void noSecondWriterInCore() throws Exception {
        Path src = findRepoRoot().resolve("watchtower-core/src/main");
        assertTrue(Files.isDirectory(src), "core sources present");
        java.util.List<String> bad = new java.util.ArrayList<>();
        try (Stream<Path> files = Files.walk(src)) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String name = p.getFileName().toString();
                if (name.equals("StateManager.java") || name.equals("OffsetState.java")) {
                    continue;
                }
                if (stripComments(Files.readString(p)).contains("updateExternalKillSession")) {
                    bad.add(p.toString());
                }
            }
        }
        assertTrue(bad.isEmpty(), "core code other than the state shims writes the external-kill record: " + bad);
    }

    private static Path findRepoRoot() {
        Path p = Paths.get("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("watchtower-neoforge-common/src/main"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("repo root not found");
        }
        return p;
    }
}
