package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Rule: any crash file nobody has reviewed counts as unreviewed however old it is. The routine scan
 * and the report reconcile must agree, so the grade does not flip between them.
 */
class CrashWindowAgreementTest {

    @TempDir
    Path tmp;

    private Path crashAt(Path server, String name, Instant when) throws Exception {
        Path dir = Files.createDirectories(server.resolve("crash-reports"));
        Path f = dir.resolve(name);
        Files.writeString(f, "---- Minecraft Crash Report ----\n");
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.from(when));
        return f;
    }

    private static int unreviewed(JsonObject cache) {
        return cache.getAsJsonObject(OpsCacheSchema.CRASHES).get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt();
    }

    private static JsonObject factsFor(Path server) {
        JsonObject facts = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", server.toString());
        facts.add("meta", meta);
        return facts;
    }

    @Test
    void oldUnreviewedCrashStaysCountedAfterTheReportReconcile() throws Exception {
        Path server = Files.createDirectories(tmp.resolve("server"));
        Path state = tmp.resolve("state.json");
        Path rollups = tmp.resolve("no-rollups.json");
        crashAt(server, "crash-old.txt", Instant.now().minusSeconds(60L * 86400));
        InMemoryOpsStore store = new InMemoryOpsStore();

        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state, false);
        OpsCacheWriter.applyScanResult(store, state, rollups, scan, OpsCacheSchema.SOURCE_SCAN);
        assertEquals(1, unreviewed(store.readDocument()), "scan");

        OpsCacheWriter.reconcileFromFacts(store, state, rollups, factsFor(server), 24);
        assertEquals(1, unreviewed(store.readDocument()), "after the report reconcile");

        CrashMtimeScanner.ScanResult again = CrashMtimeScanner.scan(server.toString(), state, false);
        OpsCacheWriter.applyScanResult(store, state, rollups, again, OpsCacheSchema.SOURCE_SCAN);
        assertEquals(1, unreviewed(store.readDocument()), "scan again");
    }

    @Test
    void reviewedOldCrashIsNotCountedAndNewUnreviewedStillIs() throws Exception {
        Path server = Files.createDirectories(tmp.resolve("server2"));
        Path state = tmp.resolve("state2.json");
        Path rollups = tmp.resolve("no-rollups2.json");
        crashAt(server, "crash-old.txt", Instant.now().minusSeconds(60L * 86400));
        crashAt(server, "crash-new.txt", Instant.now().minusSeconds(3600));
        StateManager.acknowledgeCrash(state, "crash-old.txt", Instant.now());
        InMemoryOpsStore store = new InMemoryOpsStore();

        OpsCacheWriter.reconcileFromFacts(store, state, rollups, factsFor(server), 24);
        assertEquals(1, unreviewed(store.readDocument()));

        StateManager.acknowledgeCrash(state, "crash-new.txt", Instant.now());
        OpsCacheWriter.reconcileFromFacts(store, state, rollups, factsFor(server), 24);
        assertEquals(0, unreviewed(store.readDocument()));
    }
}
