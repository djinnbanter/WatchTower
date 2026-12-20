package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportComposeOptionsCapsTest {

    private static final long MB = 1024L * 1024;
    private static final long CEILING = 512L * MB;

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void optionsCapped512Mb() {
        long huge = 10_000L * MB;
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\","
                + "\"max_zip_evidence_bytes\":" + huge + ",\"max_log_bytes_total\":" + huge
                + ",\"max_crash_bytes_each\":" + huge + ",\"max_spark_bytes\":" + huge + "}"));
        assertEquals(CEILING, o.maxZipEvidenceBytes());
        assertEquals(CEILING, o.maxLogBytesTotal());
        assertEquals(CEILING, o.maxCrashBytesEach());
        assertEquals(CEILING, o.maxSparkBytes());
        assertFalse(o.isUncapped());
    }

    @Test
    void logTailLinesCapped() {
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\","
                + "\"log_tail_lines\":5000000,"
                + "\"logs\":[{\"file\":\"latest.log\",\"mode\":\"TAIL\",\"tail_lines\":9000000}]}"));
        assertEquals(20_000, o.logTailLines());
        assertEquals(20_000, o.logs().get(0).tailLines());
    }

    @Test
    void negativeFallsBackToDefault() {
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\","
                + "\"log_tail_lines\":-5,\"max_zip_evidence_bytes\":-1,\"max_log_bytes_total\":0,"
                + "\"max_crash_bytes_each\":-100,\"max_spark_bytes\":0}"));
        assertEquals(500, o.logTailLines());
        assertEquals(SupportComposeOptions.HARD_BUDGET_BYTES, o.maxZipEvidenceBytes());
        assertEquals(SupportComposeOptions.DEFAULT_MAX_LOG_BYTES_TOTAL, o.maxLogBytesTotal());
        assertEquals(SupportComposeOptions.DEFAULT_MAX_CRASH_BYTES, o.maxCrashBytesEach());
        assertEquals(SupportComposeOptions.DEFAULT_MAX_SPARK_BYTES, o.maxSparkBytes());
    }

    @Test
    void nonNumberFallsBackToDefault() {
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\","
                + "\"log_tail_lines\":\"lots\",\"max_zip_evidence_bytes\":\"big\","
                + "\"max_log_bytes_total\":{\"x\":1},\"max_crash_bytes_each\":[1],"
                + "\"max_spark_bytes\":null,\"all_evidence\":\"yes\",\"hide_player_names\":7}"));
        assertEquals(500, o.logTailLines());
        assertEquals(SupportComposeOptions.HARD_BUDGET_BYTES, o.maxZipEvidenceBytes());
        assertEquals(SupportComposeOptions.DEFAULT_MAX_LOG_BYTES_TOTAL, o.maxLogBytesTotal());
        assertEquals(SupportComposeOptions.DEFAULT_MAX_CRASH_BYTES, o.maxCrashBytesEach());
        assertEquals(SupportComposeOptions.DEFAULT_MAX_SPARK_BYTES, o.maxSparkBytes());
        assertFalse(o.isUncapped());
        assertFalse(o.hidePlayerNames());
    }

    @Test
    void allEvidenceLiftsAllCaps() {
        long huge = 10_000L * MB;
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\","
                + "\"all_evidence\":true,\"log_tail_lines\":5000000,"
                + "\"max_zip_evidence_bytes\":" + huge + ",\"max_log_bytes_total\":" + huge
                + ",\"max_crash_bytes_each\":" + huge + ",\"max_spark_bytes\":" + huge + "}"));
        assertTrue(o.isUncapped());
        assertEquals(Long.MAX_VALUE, o.maxZipEvidenceBytes());
        assertEquals(Long.MAX_VALUE, o.maxLogBytesTotal());
        assertEquals(Long.MAX_VALUE, o.maxCrashBytesEach());
        assertEquals(Long.MAX_VALUE, o.maxSparkBytes());
        assertEquals(Integer.MAX_VALUE, o.logTailLines());
        SupportEvidenceCollector.BudgetState b = SupportEvidenceCollector.newBudget(o);
        assertTrue(b.canFit(Long.MAX_VALUE / 2));
        assertFalse(b.softExceeded());
    }

    @Test
    void hidePlayerNamesDefaultsFalse() {
        assertFalse(SupportComposeOptions.quickDefaults().hidePlayerNames());
        assertFalse(SupportComposeOptions.fromJson(json("{}")).hidePlayerNames());
        assertTrue(SupportComposeOptions.fromJson(json("{\"hide_player_names\":true}")).hidePlayerNames());
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"hide_player_names\":true}"));
        assertTrue(SupportComposeOptions.fromJson(o.toJson()).hidePlayerNames());
    }

    @Test
    void defaultStays100Mb() {
        assertEquals(100L * MB, SupportComposeOptions.quickDefaults().maxZipEvidenceBytes());
        assertEquals(100L * MB, SupportComposeOptions.fromJson(json("{\"preset\":\"custom\"}")).maxZipEvidenceBytes());
        assertEquals(100L * MB, SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .maxZipEvidenceBytes());
    }

    @Test
    void collectorHonoursUncapped(@TempDir Path dir) throws Exception {
        Path logs = Files.createDirectories(dir.resolve("logs"));
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 25_000; i++) {
            sb.append("[12:00:00] [Server thread/INFO]: line ").append(i).append('\n');
        }
        Files.writeString(logs.resolve("latest.log"), sb.toString(), StandardCharsets.UTF_8);
        SupportComposeOptions.LogSelection sel = new SupportComposeOptions.LogSelection(
                "latest.log", SupportComposeOptions.LogMode.TAIL, 500);

        SupportComposeOptions capped = SupportComposeOptions.quickDefaults();
        SupportEvidenceCollector.EvidenceStream c = SupportEvidenceCollector.collectLog(
                dir, sel, capped.maxLogBytesTotal(), SupportEvidenceCollector.newBudget(capped));
        assertEquals(500, packed(dir, c).lines().count());

        SupportComposeOptions all = SupportComposeOptions.fromJson(json("{\"all_evidence\":true}"));
        SupportEvidenceCollector.EvidenceStream u = SupportEvidenceCollector.collectLog(
                dir, sel, all.maxLogBytesTotal(), SupportEvidenceCollector.newBudget(all));
        String content = packed(dir, u);
        assertEquals(25_000, content.lines().count());
        assertTrue(content.contains("line 1\n"));
        assertTrue(u.skipReason() == null);
    }

    /** Runs a planned stream through the writer into a zip and returns the entry text. */
    private static String packed(Path dir, SupportEvidenceCollector.EvidenceStream stream) throws Exception {
        Path zip = dir.resolve("collected-" + System.nanoTime() + ".zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(),
                java.util.List.of())) {
            stream.addTo(w);
            w.commit();
        }
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(zip.toFile())) {
            return new String(zf.getInputStream(zf.getEntry(stream.zipName())).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void hugeNumberClampsInsteadOfWrapping() {
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\","
                + "\"max_zip_evidence_bytes\":1e30,\"max_log_bytes_total\":99999999999999999999999,"
                + "\"log_tail_lines\":1e20}"));
        assertEquals(CEILING, o.maxZipEvidenceBytes());
        assertEquals(CEILING, o.maxLogBytesTotal());
        assertEquals(20_000, o.logTailLines());
    }

    @Test
    void uncappedToJsonReadsClean() {
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"custom\",\"all_evidence\":true}"));
        JsonObject out = o.toJson();
        assertTrue(out.get("all_evidence").getAsBoolean());
        assertEquals(100L * MB, out.get("max_zip_evidence_bytes").getAsLong());
        assertEquals(500, out.get("log_tail_lines").getAsInt());
        assertEquals(50L * MB, out.get("max_log_bytes_total").getAsLong());
        assertTrue(SupportComposeOptions.fromJson(out).isUncapped());
        assertEquals(Long.MAX_VALUE, o.maxZipEvidenceBytes());
    }

    @Test
    void qualityGateUncappedHangBudgetIsSane(@TempDir Path dir) {
        SupportComposeOptions all = SupportComposeOptions.fromJson(json("{\"all_evidence\":true}"));
        long b = SupportQualityGate.hangBudget(all, dir);
        assertTrue(b > 0 && b < Long.MAX_VALUE, "budget " + b);
        assertEquals(100L * MB, SupportQualityGate.hangBudget(SupportComposeOptions.quickDefaults(), dir));
    }

    @Test
    void zeroCrashFilesKept() {
        SupportComposeOptions o = SupportComposeOptions.fromJson(json("{\"preset\":\"server_triage\","
                + "\"max_crash_files\":0,\"crash_last_n\":0,"
                + "\"logs\":[{\"file\":\"latest.log\",\"mode\":\"TAIL\",\"tail_lines\":0}]}"));
        assertEquals(0, o.maxCrashFiles());
        assertEquals(0, o.crashLastN());
        assertEquals(0, o.logs().get(0).tailLines());
    }
}
