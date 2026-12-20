package dev.mcstatus.watchtower.core.report.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.SupportSourcesTestAccess;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A log file the OS refuses to open must become a plain warning, never a failed report or pack. */
class UnreadableLatestLogTest {

    @TempDir
    Path temp;

    private static final com.google.gson.Gson GSON_FOR_TEST = new com.google.gson.Gson();

    private final List<Runnable> undo = new ArrayList<>();

    @AfterEach
    void unlock() {
        undo.forEach(Runnable::run);
    }

    private Path server() throws Exception {
        Path serverDir = temp.resolve("server");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.writeString(watchtower.resolve("ops-cache.json"), """
                {"schema_version": 3, "activity": {"events": []}, "issues_live": [],
                 "crashes": {"entries": [], "unreviewed": 0}}
                """, StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"),
                "[01Jan2026 12:00:00] [Server thread/INFO]: hello\n", StandardCharsets.UTF_8);
        return serverDir;
    }

    /** Makes the file unreadable for this user and proves it; the test is skipped if the OS will not let us. */
    private void deny(Path file) throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            String user = System.getProperty("user.name");
            Process p = new ProcessBuilder("icacls", file.toString(), "/deny", user + ":(R)").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            int exit = p.waitFor();
            assumeTrue(exit == 0, "icacls could not deny the read (exit " + exit + "), cannot simulate a denied read");
            undo.add(() -> {
                try {
                    new ProcessBuilder("icacls", file.toString(), "/remove:d", user).redirectErrorStream(true).start().waitFor();
                } catch (Exception ignored) {
                    // temp dir cleanup may still work
                }
            });
        } else {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
            undo.add(() -> {
                try {
                    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
                } catch (IOException ignored) {
                    // ignore
                }
            });
        }
        boolean blocked;
        try (InputStream in = Files.newInputStream(file)) {
            blocked = false;
        } catch (IOException e) {
            blocked = true;
        }
        assumeTrue(blocked, "this OS/user can still read the file (root?), cannot simulate a denied read");
    }

    private static boolean mentionsWarning(JsonObject facts) {
        JsonObject meta = facts.getAsJsonObject("meta");
        if (meta == null || !meta.has("collection_warnings")) {
            return false;
        }
        JsonArray w = meta.getAsJsonArray("collection_warnings");
        for (JsonElement e : w) {
            String s = e.getAsString();
            if (s.contains("latest.log") && s.toLowerCase().contains("read")) {
                return true;
            }
        }
        return false;
    }

    /** Every spelling of the server path a leak could take: both slash styles, and JSON-escaped backslashes. */
    private static List<String> pathForms(Path serverDir) {
        List<String> forms = new ArrayList<>();
        for (String p : List.of(serverDir.toString(), serverDir.toAbsolutePath().toString())) {
            forms.add(p);
            forms.add(p.replace('\\', '/'));
            forms.add(p.replace('/', '\\'));
            forms.add(p.replace("\\", "\\\\"));
        }
        return forms;
    }

    /** Which carve-out a document gets: only the documents that carry a path on purpose may drop it. */
    private enum Kind { NONE, BRIEF, FACTS, ENGINE_FACTS }

    private static void assertNoRawException(String text, Path serverDir) {
        assertNoRawException(text, serverDir, Kind.NONE);
    }

    private static void assertNoRawException(String text, Path serverDir, Kind kind) {
        assertFalse(text.contains("AccessDeniedException"), "raw exception text leaked");
        assertFalse(text.contains("java.nio"), "raw exception text leaked");
        String scrubbed = withoutDocumentedPaths(text, kind);
        for (String form : pathForms(serverDir)) {
            int at = scrubbed.indexOf(form);
            assertFalse(at >= 0, "a server path leaked: " + (at < 0 ? "" : scrubbed.substring(Math.max(0, at - 120), Math.min(scrubbed.length(), at + 160))));
        }
    }

    /**
     * Facts keep {@code meta.server_dir} and {@code meta.source_paths} on purpose (the engine's own facts also keep
     * {@code meta.state_file}); the brief names the server in its header and ends with a "sources on disk" line.
     * Each carve-out applies to that one kind of document only.
     */
    private static String withoutDocumentedPaths(String text, Kind kind) {
        if (kind == Kind.NONE) {
            return text;
        }
        if (kind == Kind.FACTS || kind == Kind.ENGINE_FACTS) {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            if (o.has("meta") && o.get("meta").isJsonObject()) {
                JsonObject meta = o.getAsJsonObject("meta");
                meta.remove("source_paths");
                meta.remove("server_dir");
                if (kind == Kind.ENGINE_FACTS) {
                    meta.remove("state_file");
                }
            }
            if (kind == Kind.ENGINE_FACTS) {
                dropKey(o, "marker_path"); // the backup heartbeat file location, shown in the local facts on purpose
            }
            return GSON_FOR_TEST.toJson(o);
        }
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\\R")) {
            if (!line.contains("sources on disk:") && !line.startsWith("Server: ")) {
                sb.append(line).append(String.valueOf((char) 10));
            }
        }
        return sb.toString();
    }

    private static void dropKey(JsonElement el, String key) {
        if (el.isJsonObject()) {
            el.getAsJsonObject().remove(key);
            el.getAsJsonObject().entrySet().forEach(e -> dropKey(e.getValue(), key));
        } else if (el.isJsonArray()) {
            el.getAsJsonArray().forEach(e -> dropKey(e, key));
        }
    }

    private static boolean isText(String name) {
        for (String ext : List.of(".json", ".txt", ".md", ".log", ".conf", ".toml", ".properties", ".csv", ".html", ".yaml")) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    /** Reads every text entry of the pack and checks none holds the server path or a raw exception. */
    private static String assertZipClean(Path zip, Path serverDir) throws IOException {
        String manifest = null;
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                if (!isText(e.getName())) {
                    continue;
                }
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                String entry = e.getName();
                Kind kind = entry.startsWith("report/") && entry.contains("brief") ? Kind.BRIEF
                        : entry.startsWith("report/") && entry.contains("facts") ? Kind.FACTS : Kind.NONE;
                assertNoRawException(text, serverDir, kind);
                if (e.getName().equals("manifest.json")) {
                    manifest = text;
                }
            }
        }
        assertNotNull(manifest, "pack has no manifest.json");
        return manifest;
    }

    private static boolean anyWarningMentions(JsonObject facts, String needle) {
        JsonObject meta = facts.getAsJsonObject("meta");
        if (meta == null || !meta.has("collection_warnings")) {
            return false;
        }
        for (JsonElement e : meta.getAsJsonArray("collection_warnings")) {
            if (e.getAsString().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String skipReason(String manifestJson, String file) {
        for (JsonElement e : JsonParser.parseString(manifestJson).getAsJsonObject().getAsJsonArray("evidence")) {
            JsonObject row = e.getAsJsonObject();
            if (file.equals(row.get("file").getAsString())) {
                return row.has("skipped") ? row.get("skipped").getAsString() : null;
            }
        }
        return "<no row>";
    }

    @Test
    void reportStillBuildsAndSaysLatestLogWasUnreadable() throws Exception {
        Path serverDir = server();
        deny(serverDir.resolve("logs/latest.log"));
        Path reportDir = serverDir.resolve("watchtower");
        ReportConfig config = ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .stateFile(reportDir.resolve(WatchtowerFiles.STATE_FILENAME).toAbsolutePath().toString())
                .lookbackHours(24).incremental(false).javaRunning(false).panelRunning(false)
                .loader("neoforge").build();

        ReportEngine.ReportResult r = ReportEngine.run(config, reportDir);

        assertTrue(r.success(), "report failed: " + r.message());
        assertNoRawException(r.message(), serverDir);
        assertTrue(mentionsWarning(r.facts()), "no latest.log warning in " + r.facts().getAsJsonObject("meta"));
        assertNotNull(r.briefPath());
        String brief = Files.readString(r.briefPath());
        assertTrue(brief.contains("collection warning"), "brief does not point at the warning");
        assertNoRawException(brief, serverDir, Kind.BRIEF);
        assertNoRawException(GSON_FOR_TEST.toJson(r.facts()), serverDir, Kind.ENGINE_FACTS);
    }

    @Test
    void supportPackStillBuildsAndSaysLatestLogWasUnreadable() throws Exception {
        Path serverDir = server();
        Path watchtower = serverDir.resolve("watchtower");
        deny(serverDir.resolve("logs/latest.log"));

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"), "test-host",
                "neoforge", "none", true, 15));

        assertTrue(Files.isRegularFile(result.zipPath()));
        JsonObject facts = JsonParser.parseString(result.factsJson()).getAsJsonObject();
        assertTrue(mentionsWarning(facts), "no latest.log warning in " + facts.getAsJsonObject("meta"));
        assertNoRawException(result.briefText(), serverDir, Kind.BRIEF);
        assertTrue(result.briefText().contains("collection warning"), "brief does not point at the warning");
        String stored = facts.getAsJsonObject("meta").getAsJsonArray("collection_warnings").get(0).getAsString();
        assertTrue(result.briefText().contains("\n  " + stored + "\n"), "brief does not list the warning: " + stored);
        for (String form : pathForms(serverDir)) {
            assertFalse(stored.contains(form), "the stored warning holds a server path: " + stored);
        }
        assertNoRawException(result.factsJson(), serverDir, Kind.FACTS);
        String manifest = assertZipClean(result.zipPath(), serverDir);
        assertEquals("unreadable", skipReason(manifest, "evidence/logs/latest.log"), manifest);
    }

    @Test
    void triagePackSkipsTheBootExcerptAsUnreadable() throws Exception {
        Path serverDir = server();
        Path watchtower = serverDir.resolve("watchtower");
        deny(serverDir.resolve("logs/latest.log"));

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"), "test-host",
                "neoforge", "none", true, 15,
                SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE),
                null, null, null, null, null));

        JsonObject facts = JsonParser.parseString(result.factsJson()).getAsJsonObject();
        assertTrue(mentionsWarning(facts), "no latest.log warning in " + facts.getAsJsonObject("meta"));
        String manifest = assertZipClean(result.zipPath(), serverDir);
        assertEquals("unreadable", skipReason(manifest, "evidence/logs-boot-excerpt.txt"), manifest);
    }

    @Test
    void missingLatestLogGivesNoCollectionWarning() throws Exception {
        Path serverDir = server();
        Files.delete(serverDir.resolve("logs/latest.log"));
        Path watchtower = serverDir.resolve("watchtower");

        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"), "test-host",
                "neoforge", "none", true, 15));

        JsonObject facts = JsonParser.parseString(result.factsJson()).getAsJsonObject();
        assertFalse(anyWarningMentions(facts, "latest.log"), "a missing log must not raise a warning");
        assertFalse(anyWarningMentions(facts, "could not read"), "a missing log must not raise a warning");
        String manifest = assertZipClean(result.zipPath(), serverDir);
        assertNotEquals("unreadable", skipReason(manifest, "evidence/logs/latest.log"), manifest);

        Path reportDir = watchtower;
        ReportConfig config = ReportConfig.builder()
                .serverDir(serverDir.toAbsolutePath().toString())
                .stateFile(reportDir.resolve(WatchtowerFiles.STATE_FILENAME).toAbsolutePath().toString())
                .lookbackHours(24).incremental(false).javaRunning(false).panelRunning(false)
                .loader("neoforge").build();
        ReportEngine.ReportResult r = ReportEngine.run(config, reportDir);
        assertTrue(r.success(), "report failed: " + r.message());
        assertFalse(anyWarningMentions(r.facts(), "could not read"), "a missing log must not raise a warning");
    }

    @Test
    void warningIsAddedEvenWhenFactsHaveNoMetaObject() throws Exception {
        Path serverDir = server();
        deny(serverDir.resolve("logs/latest.log"));
        JsonObject facts = new JsonObject();

        SupportComposer.addUnreadableLogWarnings(facts, serverDir, SupportComposeOptions.quickDefaults());

        assertTrue(facts.has("meta"), "meta was not created");
        assertTrue(mentionsWarning(facts), String.valueOf(facts));
    }
}
