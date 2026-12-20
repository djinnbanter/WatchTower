package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SupportQualityGateTest {

    @TempDir
    Path temp;

    private static SupportQualityGate.Check find(SupportQualityGate.Result r, String id) {
        return r.checks().stream().filter(c -> id.equals(c.id())).findFirst().orElseThrow();
    }

    @Test
    void missingSelectedLogIsWarnNotBlock() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, "{\"schema_version\":3}", StandardCharsets.UTF_8);

        JsonObject catalog = new JsonObject();
        catalog.add("logs", new JsonArray());
        catalog.add("crashes", new JsonArray());

        SupportComposeOptions options = SupportComposeOptions.quickDefaults().toBuilder()
                .logs(List.of(new SupportComposeOptions.LogSelection(
                        "latest.log", SupportComposeOptions.LogMode.TAIL, 500)))
                .build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.load(ops), catalog, options);
        SupportQualityGate.Check c = find(r, "log_present");
        assertEquals(SupportQualityGate.Status.WARN, c.status());
        assertTrue(r.overrideAllowed());
        assertTrue(r.hasWarnings());
    }

    @Test
    void crashRelevantWithoutCrashWarns() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "line\n", StandardCharsets.UTF_8);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"schema_version":3,"mods_light":{"mods":[{"id":"x"}]},"server":{"loader":"neoforge"}}
                """, StandardCharsets.UTF_8);

        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", 1_700_000_000L);
        logs.add(log);
        catalog.add("logs", logs);
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-2026.txt");
        crash.addProperty("mtime", 1_700_000_100L);
        crashes.add(crash);
        catalog.add("crashes", crashes);

        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder()
                .category("server_lag")
                .crashFiles(List.of())
                .includeCrashes(false)
                .build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.load(ops), catalog, options);
        assertEquals(SupportQualityGate.Status.WARN, find(r, "crash_if_relevant").status());
    }

    @Test
    void incidentWindowWarnsWhenLogOlderThanCrashBeyondGrace() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "line\n", StandardCharsets.UTF_8);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"schema_version":3,"mods_light":{"mods":[{"id":"x"}]},"server":{"loader":"neoforge"}}
                """, StandardCharsets.UTF_8);

        long crashMtime = 1_700_000_000L;
        long logMtime = crashMtime - (3L * 60L * 60L);

        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", logMtime);
        logs.add(log);
        catalog.add("logs", logs);
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-old.txt");
        crash.addProperty("mtime", crashMtime);
        crashes.add(crash);
        catalog.add("crashes", crashes);

        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder()
                .crashFiles(List.of("crash-old.txt"))
                .build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.load(ops), catalog, options);
        assertEquals(SupportQualityGate.Status.WARN, find(r, "incident_window").status());
    }

    @Test
    void laterLogsAreNamedOnceWithTheCrashDay() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "line\n", StandardCharsets.UTF_8);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"schema_version":3,"mods_light":{"mods":[{"id":"x"}]},"server":{"loader":"neoforge"}}
                """, StandardCharsets.UTF_8);
        long crashMtime = java.time.ZonedDateTime.of(2026, 11, 25, 12, 0, 0, 0, java.time.ZoneId.systemDefault())
                .toEpochSecond();
        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", crashMtime + 20L * 24 * 3600);
        logs.add(log);
        catalog.add("logs", logs);
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-old.txt");
        crash.addProperty("mtime", crashMtime);
        crashes.add(crash);
        catalog.add("crashes", crashes);
        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder().crashFiles(List.of("crash-old.txt")).build();
        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.load(ops), catalog, options);
        String message = find(r, "incident_window").message();
        assertTrue(message.startsWith("The logs here are from a later run than the crash on 25 Nov, so they won't show what led up to it."), message);
        long lines = r.checks().stream().filter(c -> c.message() != null && c.message().contains("later run than the crash")).count();
        assertEquals(1, lines);
    }

    @Test
    void incidentWindowSkipsWhenNoCrashSelected() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "line\n", StandardCharsets.UTF_8);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"schema_version":3,"mods_light":{"mods":[{"id":"x"}]},"server":{"loader":"neoforge"}}
                """, StandardCharsets.UTF_8);

        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", 1_700_000_000L);
        logs.add(log);
        catalog.add("logs", logs);
        catalog.add("crashes", new JsonArray());

        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.QUICK)
                .toBuilder()
                .category("other")
                .crashFiles(List.of())
                .build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.load(ops), catalog, options);
        assertEquals(SupportQualityGate.Status.SKIP, find(r, "incident_window").status());
        assertFalse(find(r, "incident_window").message().contains("later run"));
    }

    @Test
    void hangDumpSkipsWithoutContext() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, "{}", StandardCharsets.UTF_8);

        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, OpsCacheReader.load(ops), new JsonObject(), SupportComposeOptions.quickDefaults());
        assertEquals(SupportQualityGate.Status.SKIP, find(r, "hang_dump").status());
    }

    @Test
    void hangDumpWarnsWhenSoftHangWithoutDump() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"soft_hang":{"active":true,"stall_seconds":48,"phase":"ticking"}}
                """, StandardCharsets.UTF_8);

        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, OpsCacheReader.load(ops), new JsonObject(), SupportComposeOptions.quickDefaults());
        assertEquals(SupportQualityGate.Status.WARN, find(r, "hang_dump").status());
    }

    @Test
    void hangDumpPassesWhenFilePresentAndPackable() throws Exception {
        Path serverDir = temp.resolve("server");
        Path hangs = serverDir.resolve("watchtower/hangs");
        Files.createDirectories(hangs);
        Files.writeString(hangs.resolve("hang-test.txt"), "dump\n", StandardCharsets.UTF_8);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"soft_hang":{"active":true,"stall_seconds":48}}
                """, StandardCharsets.UTF_8);

        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, OpsCacheReader.load(ops), new JsonObject(), SupportComposeOptions.quickDefaults());
        assertEquals(SupportQualityGate.Status.PASS, find(r, "hang_dump").status());
    }

    @Test
    void hangDumpWarnsWhenFileTooLargeForHardBudget() throws Exception {
        Path serverDir = temp.resolve("server-big");
        Path hangs = serverDir.resolve("watchtower/hangs");
        Files.createDirectories(hangs);
        byte[] big = new byte[64 * 1024];
        Arrays.fill(big, (byte) 'x');
        Files.write(hangs.resolve("hang-big.txt"), big);
        Path ops = temp.resolve("ops-big.json");
        Files.writeString(ops, """
                {"soft_hang":{"active":true,"stall_seconds":48}}
                """, StandardCharsets.UTF_8);

        SupportComposeOptions opts = SupportComposeOptions.quickDefaults().toBuilder()
                .maxZipEvidenceBytes(1024)
                .build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, OpsCacheReader.load(ops), new JsonObject(), opts);
        assertEquals(SupportQualityGate.Status.WARN, find(r, "hang_dump").status());
        assertTrue(find(r, "hang_dump").message().toLowerCase().contains("large")
                || find(r, "hang_dump").message().toLowerCase().contains("limit"));
    }

    @Test
    void secretsRedactedPassesWhenCanaryIsScrubbed() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, "{}", StandardCharsets.UTF_8);

        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, OpsCacheReader.load(ops), new JsonObject(), SupportComposeOptions.quickDefaults());
        SupportQualityGate.Check c = find(r, "secrets_redacted");
        assertEquals(SupportQualityGate.Status.PASS, c.status());
        assertTrue(c.message().toLowerCase().contains("strip")
                || c.message().toLowerCase().contains("redact"));
    }

    @Test
    void checkSecretsRedactedWarnsIfCanaryLeaks() {
        String canary = """
                password=hunter2
                host 203.0.113.10
                id 123e4567-e89b-12d3-a456-426614174000
                bare 7c1e4b9a2f3d4e8a9b6c1d2e3f4a5b6c
                """;
        String scrubbed = SupportRedactor.redactText(canary);
        assertFalse(scrubbed.contains("hunter2"));
        assertFalse(scrubbed.contains("203.0.113.10"));
        assertFalse(scrubbed.contains("123e4567-e89b-12d3-a456-426614174000"));
        assertFalse(scrubbed.contains("7c1e4b9a2f3d4e8a9b6c1d2e3f4a5b6c"));

        SupportQualityGate.Check ok = SupportQualityGate.checkSecretsRedacted();
        assertEquals(SupportQualityGate.Status.PASS, ok.status());
    }

    @Test
    void allGreenWhenLogModsEnvPresent() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"), "ok\n", StandardCharsets.UTF_8);
        Path ops = temp.resolve("ops-cache.json");
        Files.writeString(ops, """
                {"schema_version":3,"mods_light":{"mods":[{"id":"jei"}]},"server":{"loader":"neoforge"}}
                """, StandardCharsets.UTF_8);

        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", 1_700_000_000L);
        logs.add(log);
        catalog.add("logs", logs);
        catalog.add("crashes", new JsonArray());

        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.QUICK)
                .toBuilder()
                .category("other")
                .build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.load(ops), catalog, options);
        assertEquals(0, r.summary().warn());
        assertFalse(r.hasWarnings());
    }

    private static JsonObject catalogWithCrashes(long... mtimes) {
        JsonObject catalog = new JsonObject();
        JsonArray crashes = new JsonArray();
        for (int i = 0; i < mtimes.length; i++) {
            JsonObject c = new JsonObject();
            c.addProperty("file", "crash-" + i + ".txt");
            c.addProperty("mtime", mtimes[i]);
            crashes.add(c);
        }
        catalog.add("crashes", crashes);
        return catalog;
    }

    @Test
    void loaderFromFactsPassesWhenOpsHasNoServerKey() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        JsonObject ops = OpsCacheReader.load(writeOps("{\"schema_version\":3,\"mods_light\":{\"mods\":[{\"id\":\"x\"}]}}"));
        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, ops, new JsonObject(), SupportComposeOptions.quickDefaults(), "neoforge", "21.1.267");
        assertEquals(SupportQualityGate.Status.PASS, find(r, "java_loader").status());
    }

    @Test
    void loaderMissingEverywhereWarnsInPlainWords() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        JsonObject ops = OpsCacheReader.load(writeOps("{\"schema_version\":3}"));
        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, ops, new JsonObject(), SupportComposeOptions.quickDefaults(), "unknown", "");
        SupportQualityGate.Check c = find(r, "java_loader");
        assertEquals(SupportQualityGate.Status.WARN, c.status());
        assertTrue(c.message().contains("mod loader"));
    }

    @Test
    void loaderVersionBlankWarnsWhenLoaderKnown() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        JsonObject ops = OpsCacheReader.load(writeOps("{\"schema_version\":3}"));
        SupportQualityGate.Result r = SupportQualityGate.evaluate(
                serverDir, ops, new JsonObject(), SupportComposeOptions.quickDefaults(), "neoforge", "");
        SupportQualityGate.Check c = find(r, "java_loader");
        assertEquals(SupportQualityGate.Status.WARN, c.status());
        assertTrue(c.message().contains("version"));
    }

    @Test
    void autoAddedCrashesCountAsSelected() throws Exception {
        Path serverDir = temp.resolve("server");
        Files.createDirectories(serverDir);
        JsonObject ops = OpsCacheReader.load(writeOps("{\"schema_version\":3}"));
        JsonObject catalog = catalogWithCrashes(1_700_000_000L, 1_700_000_100L, 1_700_000_200L);
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", 1_700_000_200L);
        logs.add(log);
        catalog.add("logs", logs);
        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder().crashFiles(List.of()).build();
        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, ops, catalog, options);
        assertEquals(List.of("crash-2.txt", "crash-1.txt", "crash-0.txt"), SupportQualityGate.autoCrashNames(options, catalog));
        assertEquals(SupportQualityGate.Status.PASS, find(r, "crash_if_relevant").status(), find(r, "crash_if_relevant").message());
        assertNotEquals(SupportQualityGate.Status.SKIP, find(r, "incident_window").status());
    }

    @Test
    void autoCrashCountIsCappedByLastNAndMaxFiles() {
        JsonObject catalog = catalogWithCrashes(100L, 300L, 200L, 400L);
        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder().crashFiles(List.of()).crashLastN(3).maxCrashFiles(2).build();
        List<String> names = SupportQualityGate.autoCrashNames(options, catalog);
        assertEquals(List.of("crash-3.txt", "crash-1.txt"), names);
    }

    @Test
    void crashesOffMeansNothingAutoAdded() {
        JsonObject catalog = catalogWithCrashes(100L);
        SupportComposeOptions options = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder().crashFiles(List.of()).includeCrashes(false).build();
        assertTrue(SupportQualityGate.autoCrashNames(options, catalog).isEmpty());
    }

    private Path writeOps(String json) throws Exception {
        Path ops = temp.resolve("ops-" + System.nanoTime() + ".json");
        Files.writeString(ops, json, StandardCharsets.UTF_8);
        return ops;
    }
}
