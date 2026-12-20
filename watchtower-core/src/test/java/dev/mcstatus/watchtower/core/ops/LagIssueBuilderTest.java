package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LagIssueBuilderTest {

    @Test
    void buildPeekEntry_includesHintsAndNarrative() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "2026-06-22T14-03-12Z");
        incident.addProperty("pinned_at", "2026-06-22T14:03:12+00:00");
        incident.addProperty("severity", "critical");
        incident.addProperty("mspt", 120.4);
        incident.addProperty("tps", 8.2);
        incident.addProperty("players_online", 4);
        incident.addProperty("entities", 12400);

        JsonObject ctx = new JsonObject();
        JsonArray jobs = new JsonArray();
        JsonObject job = new JsonObject();
        job.addProperty("type", "chunky_pregen");
        job.addProperty("detail", "overworld 42%");
        jobs.add(job);
        ctx.add("background_jobs", jobs);
        JsonArray cmds = new JsonArray();
        JsonObject cmd = new JsonObject();
        cmd.addProperty("command", "/chunky continue");
        cmds.add(cmd);
        ctx.add("recent_commands", cmds);
        incident.add("context", ctx);

        JsonObject entry = LagIssueBuilder.buildPeekEntry(incident, limits());
        assertEquals("LAG-2026-06-22T14-03-12Z", entry.get("id").getAsString());
        assertFalse(entry.get("resolved").getAsBoolean());
        assertTrue(entry.get("title").getAsString().contains("MSPT"));
        assertTrue(entry.get("narrative").getAsString().contains("pregen"));
        assertTrue(entry.getAsJsonArray("hints").size() >= 2);
        assertTrue(entry.has("findings"));
        assertTrue(entry.getAsJsonArray("findings").size() >= 2);
        assertEquals("World pregen was running — overworld 42%", entry.get("primary_suspect").getAsString());
    }

    /** R53 T4 fix 1 (I1): an incident with no tick reading shows no numbers, never "MSPT 0ms - TPS 20.0". */
    @Test
    void noTickReadingShowsNoNumbers() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "2026-06-22T14-03-12Z");
        incident.addProperty("pinned_at", "2026-06-22T14:03:12+00:00");
        incident.addProperty("severity", "warning");
        incident.addProperty("players_online", 2);

        JsonObject entry = LagIssueBuilder.buildPeekEntry(incident, limits());
        String title = entry.get("title").getAsString();
        String narrative = entry.get("narrative").getAsString();
        assertFalse(title.contains("MSPT") || title.contains("TPS") || title.contains("20.0"), title);
        assertFalse(narrative.contains("MSPT") || narrative.contains("TPS") || narrative.contains("20.0"), narrative);
        assertTrue(narrative.contains("2 players online"), narrative);
        JsonObject metrics = entry.getAsJsonObject("metrics");
        assertFalse(metrics.has("tps"), metrics.toString());
        assertFalse(metrics.has("mspt"), metrics.toString());
        assertEquals(2, metrics.get("players_online").getAsInt());
    }

    @Test
    void oneMissingNumberIsLeftOut() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "x");
        incident.addProperty("mspt", 88.0);
        JsonObject entry = LagIssueBuilder.buildPeekEntry(incident, limits());
        assertTrue(entry.get("title").getAsString().contains("MSPT 88ms"));
        assertFalse(entry.get("title").getAsString().contains("TPS"));
        assertTrue(entry.getAsJsonObject("metrics").has("mspt"));
        assertFalse(entry.getAsJsonObject("metrics").has("tps"));
    }

    /** The lag entry id still starts LAG-, so a lag row's incident:<id> evidence and old ledger ids keep matching. */
    @Test
    void lagEventIdStays() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "2026-06-22T14-03-12Z");
        incident.addProperty("severity", "warning");
        JsonObject entry = LagIssueBuilder.buildPeekEntry(incident, limits());
        assertTrue(entry.get("id").getAsString().startsWith("LAG-"));
        assertEquals("2026-06-22T14-03-12Z", entry.get("incident_id").getAsString());
    }

    @Test
    void buildFindings_usesQuotaWhenCpuLimitKnown() {
        JsonObject incident = new JsonObject();
        incident.addProperty("players_online", 1);
        JsonObject ctx = new JsonObject();
        ctx.addProperty("cpu_cores_used", 10.5);
        ctx.addProperty("cpu_limit_cores", 12.0);
        ctx.addProperty("host_cpu_pct", 7.0);
        incident.add("context", ctx);

        JsonArray findings = LagIssueBuilder.buildFindings(incident, limits());
        boolean hasCpu = false;
        for (JsonElement el : findings) {
            JsonObject f = el.getAsJsonObject();
            if ("host_cpu".equals(f.get("category").getAsString())) {
                hasCpu = true;
                assertTrue(f.get("text").getAsString().contains("vs plan"));
                assertTrue(f.get("text").getAsString().contains("12.0"));
            }
        }
        assertTrue(hasCpu);
    }

    @Test
    void buildFindings_skipsCpuWhenUnderQuota() {
        JsonObject incident = new JsonObject();
        incident.addProperty("players_online", 1);
        JsonObject ctx = new JsonObject();
        ctx.addProperty("cpu_cores_used", 3.0);
        ctx.addProperty("cpu_limit_cores", 12.0);
        ctx.addProperty("host_cpu_pct", 90.0);
        incident.add("context", ctx);

        JsonArray findings = LagIssueBuilder.buildFindings(incident, limits());
        for (JsonElement el : findings) {
            assertNotEquals("host_cpu", el.getAsJsonObject().get("category").getAsString());
        }
    }

    @Test
    void buildFindings_fallsBackToHostCpuWithoutLimit() {
        JsonObject incident = new JsonObject();
        incident.addProperty("players_online", 1);
        JsonObject ctx = new JsonObject();
        ctx.addProperty("host_cpu_pct", 90.0);
        incident.add("context", ctx);

        JsonArray findings = LagIssueBuilder.buildFindings(incident, limits());
        boolean hasCpu = false;
        for (JsonElement el : findings) {
            JsonObject f = el.getAsJsonObject();
            if ("host_cpu".equals(f.get("category").getAsString())) {
                hasCpu = true;
                assertTrue(f.get("text").getAsString().contains("Host CPU elevated"));
            }
        }
        assertTrue(hasCpu);
    }

    @Test
    void buildFindings_tagsConfirmedVsManual() {
        JsonObject incident = new JsonObject();
        incident.addProperty("players_online", 1);
        incident.addProperty("entities", 9000);
        JsonArray findings = LagIssueBuilder.buildFindings(incident, limits());
        boolean hasManual = false;
        boolean hasEntities = false;
        for (JsonElement el : findings) {
            JsonObject f = el.getAsJsonObject();
            if ("manual".equals(f.get("kind").getAsString())) hasManual = true;
            if ("entities".equals(f.get("category").getAsString())) hasEntities = true;
        }
        assertTrue(hasEntities);
        assertTrue(hasManual);
    }

    @Test
    void buildFindings_usesSparkWhenCorrelated() {
        JsonObject incident = new JsonObject();
        incident.addProperty("pinned_at", java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        incident.addProperty("players_online", 2);

        JsonObject spark = new JsonObject();
        spark.addProperty("fresh", true);
        spark.addProperty("captured_at", java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        JsonArray hints = new JsonArray();
        JsonObject hint = new JsonObject();
        hint.addProperty("mod_id", "sable");
        hint.addProperty("pct", 21.0);
        hint.addProperty("summary", "SubLevelContainer.tick");
        hints.add(hint);
        spark.add("mod_hints", hints);

        JsonArray findings = LagIssueBuilder.buildFindings(incident, spark, limits());
        boolean hasSpark = false;
        for (JsonElement el : findings) {
            JsonObject f = el.getAsJsonObject();
            if ("spark".equals(f.get("category").getAsString())) {
                hasSpark = true;
                assertEquals("confirmed", f.get("kind").getAsString());
            }
        }
        assertTrue(hasSpark);
        assertTrue(LagIssueBuilder.buildPeekEntry(incident, spark, limits()).get("primary_suspect").getAsString()
                .contains("sable"));
    }

    @Test
    void buildPeekEntry_prefersAttachedTopModsOverCorrelatedSpark() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "2026-07-19T18-15-12Z");
        incident.addProperty("pinned_at", java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        incident.addProperty("severity", "critical");
        incident.addProperty("mspt", 95);
        incident.addProperty("tps", 12);
        incident.addProperty("spark_profile_path",
                "watchtower/spark-upload/auto-2026-07-19T18-15-12Z.sparkprofile");
        JsonArray topMods = new JsonArray();
        JsonObject create = new JsonObject();
        create.addProperty("mod_id", "create");
        create.addProperty("pct", 34.2);
        create.addProperty("display_name", "Create");
        topMods.add(create);
        incident.add("top_mods", topMods);
        JsonObject auto = new JsonObject();
        auto.addProperty("status", "ok");
        incident.add("spark_auto_capture", auto);

        JsonObject spark = new JsonObject();
        spark.addProperty("fresh", true);
        spark.addProperty("captured_at", java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        JsonArray hints = new JsonArray();
        JsonObject vanilla = new JsonObject();
        vanilla.addProperty("mod_id", "minecraft");
        vanilla.addProperty("pct", 80.0);
        vanilla.addProperty("summary", "tick");
        hints.add(vanilla);
        JsonObject other = new JsonObject();
        other.addProperty("mod_id", "sable");
        other.addProperty("pct", 21.0);
        other.addProperty("summary", "tick");
        hints.add(other);
        spark.add("mod_hints", hints);

        JsonObject entry = LagIssueBuilder.buildPeekEntry(incident, spark, limits());
        assertEquals("create", entry.getAsJsonArray("top_mods").get(0).getAsJsonObject()
                .get("mod_id").getAsString());
        assertEquals("watchtower/spark-upload/auto-2026-07-19T18-15-12Z.sparkprofile",
                entry.get("spark_profile_path").getAsString());
        assertEquals("ok", entry.get("spark_auto_capture_status").getAsString());
        assertTrue(entry.get("primary_suspect").getAsString().contains("Create"));
        assertTrue(entry.get("primary_suspect").getAsString().contains("auto-profiled"));
        assertFalse(entry.get("primary_suspect").getAsString().toLowerCase().contains("minecraft"));
    }

    @Test
    void primarySuspect_skipsVanillaInCorrelatedSpark() {
        JsonObject incident = new JsonObject();
        incident.addProperty("pinned_at", java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        incident.addProperty("players_online", 0);

        JsonObject spark = new JsonObject();
        spark.addProperty("fresh", true);
        spark.addProperty("captured_at", java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        JsonArray hints = new JsonArray();
        JsonObject vanilla = new JsonObject();
        vanilla.addProperty("mod_id", "neoforge");
        vanilla.addProperty("pct", 40.0);
        vanilla.addProperty("summary", "eventbus");
        hints.add(vanilla);
        JsonObject mod = new JsonObject();
        mod.addProperty("mod_id", "create");
        mod.addProperty("pct", 22.0);
        mod.addProperty("summary", "tick");
        hints.add(mod);
        spark.add("mod_hints", hints);

        String suspect = LagIssueBuilder.primarySuspect(incident, spark, limits());
        assertNotNull(suspect);
        assertTrue(suspect.contains("create"));
        assertFalse(suspect.toLowerCase().contains("neoforge"));
    }

    @Test
    void sparkCorrelates_withinSixtyMinutes() {
        java.time.ZonedDateTime pin = java.time.ZonedDateTime.now().minusMinutes(30);
        JsonObject incident = new JsonObject();
        incident.addProperty("pinned_at", pin.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));

        JsonObject spark = new JsonObject();
        spark.addProperty("fresh", true);
        spark.addProperty("captured_at", pin.plusMinutes(20)
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));

        assertTrue(LagIssueBuilder.sparkCorrelates(incident, spark, limits()));
    }

    @Test
    void sparkCorrelates_outsideSixtyMinutes() {
        java.time.ZonedDateTime pin = java.time.ZonedDateTime.now().minusMinutes(120);
        JsonObject incident = new JsonObject();
        incident.addProperty("pinned_at", pin.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));

        JsonObject spark = new JsonObject();
        spark.addProperty("fresh", true);
        spark.addProperty("captured_at", pin.plusMinutes(90)
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));

        assertFalse(LagIssueBuilder.sparkCorrelates(incident, spark, limits()));
    }

    @Test
    void sparkCorrelates_rejectsStaleAndNullTimes() {
        JsonObject incident = new JsonObject();
        incident.addProperty("pinned_at", java.time.ZonedDateTime.now()
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));

        JsonObject stale = new JsonObject();
        stale.addProperty("fresh", false);
        stale.addProperty("captured_at", java.time.ZonedDateTime.now()
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        assertFalse(LagIssueBuilder.sparkCorrelates(incident, stale, limits()));

        JsonObject missingCapture = new JsonObject();
        missingCapture.addProperty("fresh", true);
        assertFalse(LagIssueBuilder.sparkCorrelates(incident, missingCapture, limits()));

        JsonObject noPin = new JsonObject();
        JsonObject spark = new JsonObject();
        spark.addProperty("fresh", true);
        spark.addProperty("captured_at", java.time.ZonedDateTime.now()
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        assertFalse(LagIssueBuilder.sparkCorrelates(noPin, spark, limits()));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    @Test
    void peekEntryStartsAtTheIncidentStartWhenItHasOne() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "x1");
        incident.addProperty("pinned_at", "2026-11-02T21:01:00+00:00");
        incident.addProperty("started_at", "2026-11-02T20:58:00+00:00");
        assertEquals("2026-11-02T20:58:00+00:00",
                LagIssueBuilder.buildPeekEntry(incident, limits()).get("started_at").getAsString());
    }

    @Test
    void peekEntryStartsAtTheCaptureTimeWhenTheIncidentHasNoStart() {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "x2");
        incident.addProperty("pinned_at", "2026-11-02T21:01:00+00:00");
        assertEquals("2026-11-02T21:01:00+00:00",
                LagIssueBuilder.buildPeekEntry(incident, limits()).get("started_at").getAsString());
    }
}
