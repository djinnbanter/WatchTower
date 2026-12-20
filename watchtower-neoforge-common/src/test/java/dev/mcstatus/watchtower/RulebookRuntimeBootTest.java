package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.rulebook.RulebookKeys;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R65 T17 (MOD-09): the rulebook boot body lives in {@link RulebookRuntime#start}; storage only delegates. */
class RulebookRuntimeBootTest {

    private static final String FILE = "crash-2026-10-20_12.00.00-server.txt";
    private static final String OLD = "create-contraption-npe";
    private static final String NEW = "crash.create.contraption-null-axis";
    private static final java.time.Clock CLOCK =
            java.time.Clock.fixed(java.time.Instant.parse("2026-11-12T12:00:00Z"), java.time.ZoneOffset.UTC);

    @TempDir
    Path server;

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    private void writeState(String json) throws Exception {
        Path p = WatchtowerFiles.state(server);
        Files.createDirectories(p.getParent());
        StateFile.write(p, JsonParser.parseString(json).getAsJsonObject());
    }

    private RulebookRuntime.BootOptions opts(RulebookService.BundleSource bundle) {
        return new RulebookRuntime.BootOptions(bundle, null, RulebookKeys.fromClasspath(), CLOCK,
                WatchtowerStorage.bootSteps(server));
    }

    @Test
    void bootThroughRuntimeInstallsTheBook() throws Exception {
        writeState("{\"acknowledged_crashes\":{\"" + FILE
                + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\"" + OLD + "\"}}}");
        RulebookService s = RulebookRuntime.start(server, LoggerFactory.getLogger("test"),
                opts(RulebookService::builtinResourceStream));
        assertSame(s, RulebookRuntime.service());
        assertTrue(s.current().rules().stream().anyMatch(r -> r.id().equals(NEW)));
        JsonObject after = StateFile.load(WatchtowerFiles.state(server));
        assertEquals(NEW, after.getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE)
                .get("rule_id").getAsString());
    }

    @Test
    void bootBadBundleKeepsBuiltin() throws Exception {
        RulebookService s = RulebookRuntime.start(server, LoggerFactory.getLogger("test"), opts(() -> {
            throw new java.io.IOException("bundle unreadable (test)");
        }));
        assertSame(s, RulebookRuntime.service());
        assertFalse(s.current().rules().isEmpty(), "the built-in book is still installed");
        assertEquals(List.of(), RulebookRuntime.confOldIdNotices());
    }

    private static final String RELOAD_OLD = "test.t9.reload-old";
    private static final String RELOAD_NEW = "issue.lag.t9-reload-new";

    private static byte[] builtinBytes() throws Exception {
        try (InputStream in = RulebookService.builtinResourceStream()) {
            return in.readAllBytes();
        }
    }

    /** The built-in bundle plus one rule that renames {@link #RELOAD_OLD}: a book that changed under a reload. */
    private static byte[] builtinWithRename() throws Exception {
        JsonObject root;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(builtinBytes()))) {
            root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
        JsonObject rule = JsonParser.parseString("""
                {"id":"%s","shows_on":"issues",
                 "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                 "priority":50,"when":{"fact":"mc.tps.overworld.mspt","above":50},
                 "result":{"severity":"warning"},"text":{"summary":"Tick lag detected"},"replaces":"%s"}
                """.formatted(RELOAD_NEW, RELOAD_OLD)).getAsJsonObject();
        JsonObject entry = new JsonObject();
        entry.addProperty("file", "rules/issue/lag/t9-reload-new.yaml");
        entry.add("rule", rule);
        root.getAsJsonArray("rules").add(entry);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(root.toString().getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    /** A real book change after boot runs the migration through the listener that {@code start} installed. */
    @Test
    void migrationRunsOnBookChange() throws Exception {
        AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
        RulebookService s = RulebookRuntime.start(server, LoggerFactory.getLogger("test"),
                opts(() -> new ByteArrayInputStream(bundle.get())));
        writeState("{\"acknowledged_crashes\":{\"" + FILE + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\","
                + "\"by\":\"wtadmin\",\"rule_id\":\"" + RELOAD_OLD + "\"}}}");
        bundle.set(builtinWithRename());
        RulebookUpdate.reload(new RulebookUpdate.Handles(server, s, new InMemoryStateStore(), new InMemoryOpsStore(),
                () -> new ByteArrayInputStream(bundle.get()), List.of(), "test"));
        RulebookRuntime.awaitMigrationsForTest();
        assertTrue(s.current().rules().stream().anyMatch(r -> r.id().equals(RELOAD_NEW)), "the new book is live");
        JsonObject after = StateFile.load(WatchtowerFiles.state(server));
        assertEquals(RELOAD_NEW, after.getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE)
                .get("rule_id").getAsString(), "the book change renamed the old id in saved history");
    }

    @Test
    void watchtowerStorageHasNoBootBody() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) {
            root = root.getParent();
        }
        Path file = root.resolve(
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/WatchtowerStorage.java");
        String src = Files.readString(file);
        assertFalse(src.contains("migrateOnBookChange"), "the book-change migration moved to RulebookRuntime");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?m)^    (?:public )?static RulebookService startRulebook\\([^{]*\\{([^}]*)\\}").matcher(src);
        int n = 0;
        while (m.find()) {
            n++;
            String body = m.group(1).trim();
            assertTrue(body.startsWith("return ") && body.endsWith(";") && body.indexOf(';') == body.length() - 1,
                    "startRulebook body is one return: " + body);
        }
        assertEquals(8, n, "all eight startRulebook overloads were scanned");
    }
}
