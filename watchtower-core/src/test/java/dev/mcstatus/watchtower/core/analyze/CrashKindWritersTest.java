package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R10 Task 7: code that used to write a crash kind or a rule id hands that job to a rule. */
class CrashKindWritersTest {

    private static final String WATCHDOG_EXC =
            "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds";

    @TempDir
    Path tmp;

    @Test
    void pregenComesFromTheRule() throws Exception {
        String facts = Files.readString(repoFile(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/analyze/FactsBuilder.java"));
        assertFalse(facts.contains("FK_WATCHDOG_PREGEN"), "FactsBuilder must not assign watchdog_pregen itself");

        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", tmp.toString());
        staging.add("meta", meta);
        JsonObject mc = new JsonObject();
        mc.addProperty("server_started", "2026-06-03T10:00:00+01:00");
        JsonArray crashes = new JsonArray();
        JsonObject wd = new JsonObject();
        wd.addProperty("file", "crash-wd.txt");
        wd.addProperty("time", "2026-06-03T15:00:45+01:00");
        wd.addProperty("exception", WATCHDOG_EXC);
        crashes.add(wd);
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        JsonObject optional = new JsonObject();
        JsonObject mapRender = new JsonObject();
        mapRender.addProperty("active", true);
        mapRender.addProperty("source", "squaremap");
        optional.add("map_render", mapRender);
        staging.add("optional", optional);

        JsonObject out = FactsBuilder.buildFacts(staging,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonObject row = out.getAsJsonObject("optional").getAsJsonArray("crash_summaries")
                .get(0).getAsJsonObject();
        assertEquals("watchdog_pregen", row.get("failure_kind").getAsString());
        assertEquals("crash.watchdog.pregen", row.get("rule_id").getAsString());
        assertEquals("squaremap", row.get("stall_mod_id").getAsString());
    }

    @Test
    void externalKillRowCarriesRuleId() throws Exception {
        String[][] sources = {
                {"watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/http/routes/CrashRoutes.java",
                        "JsonObject externalKillToCrashRow"},
                {"web/dashboard-archive-2026-12/scripts/fixture-api-core.ts", "function externalKillToCrashRow"}};
        for (String[] s : sources) {
            Path file = findRepoFile(s[0]);
            if (file == null && s[0].startsWith("web/dashboard-archive-2026-12/")) {
                // The public export has no archive, so the archived preview fixture is checked only where it exists.
                // Say so in the test output, so a missing file is never silent.
                System.out.println("CrashKindWritersTest: skipped " + s[0] + " (archive not in this tree)");
                continue;
            }
            String src = Files.readString(file != null ? file : repoFile(s[0]));
            int def = src.indexOf(s[1]);
            assertTrue(def >= 0, s[0]);
            String body = functionBody(src, def);
            assertTrue(body.contains("\"external_kill\"") || body.contains("'external_kill'"), s[0] + " kind");
            assertTrue(body.contains("rule_id") && body.contains("crash.external.kill"), s[0] + " rule_id");
        }
    }

    @Test
    void scannerStampsRunnerKind() throws Exception {
        Path server = tmp.resolve("server");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Files.writeString(crashDir.resolve("oom.txt"), """
                ---- Minecraft Crash Report ----
                Description: Exception in server tick loop
                java.lang.OutOfMemoryError: Java heap space
                """, StandardCharsets.UTF_8);
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), tmp.resolve("state.json"));
        CrashMtimeScanner.CrashEntry entry = scan.entries().get(0);
        assertEquals("host_resource", entry.failureKind());
        assertEquals("crash.host.resource", entry.ruleId());
    }

    @Test
    void everyWriterRuleIdIsInTheCatalogue() throws Exception {
        java.util.Set<String> catalogue = new java.util.HashSet<>();
        for (var rule : RulebookService.builtin().current().rules()) {
            catalogue.add(rule.id());
        }
        java.util.Set<String> stamped = new java.util.TreeSet<>();
        stamped.add("crash.external.kill");
        stamped.add("crash.watchdog.pregen");
        stamped.add(IncidentChainBuilder.RULE_FOLLOWUP);
        // The scanner and the runner stamp a kind rule id: every id in the kind map.
        String kinds = Files.readString(repoFile(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/rules/CrashKindRules.java"));
        var m = java.util.regex.Pattern.compile("CATEGORY\\.put\\(\"([^\"]+)\"").matcher(kinds);
        int kindCount = 0;
        while (m.find()) {
            stamped.add(m.group(1));
            kindCount++;
        }
        // LL2 #4 client-on-server, LL2 #13-#20 (seven rules), LL4 task 10 kotlin-missing-library, LL4 task 12 duplicate-registry-key, LL4 task 10 mixin-injection-failed, LL4 task 12 round 3 data-file-corrupt, LL4 task 11 load-error, LL4 final review disk-full, open-files, file-access
        assertEquals(36, kindCount, "kind map size");
        for (String id : stamped) {
            assertTrue(catalogue.contains(id), "writer stamps " + id + " but the catalogue has no such rule");
        }
    }

    @Test
    void pregenMatchesWheneverTheGatePasses() throws Exception {
        String golden = Files.readString(repoFile("samples/fixtures/crash-intelligence/watchdog-pregen.txt"),
                StandardCharsets.UTF_8);
        for (String source : new String[] {"squaremap", "bluemap", "chunky", "SquareMap-Fabric", "chunky-fabric"}) {
            for (int variant = 0; variant < 2; variant++) {
                JsonObject crash;
                if (variant == 0) {
                    crash = new JsonObject();
                    crash.addProperty("file", "crash-syn.txt");
                    crash.addProperty("exception", WATCHDOG_EXC);
                } else {
                    crash = new JsonObject();
                    dev.mcstatus.watchtower.core.collect.CrashReportParser.parse(golden, java.util.List.of())
                            .applyTo(crash);
                    crash.remove("stall_mod_id");
                    crash.remove("suspect_mod_id");
                    crash.remove("primary_mod_id");
                }
                JsonObject chunkGen = new JsonObject();
                chunkGen.addProperty("active", true);
                chunkGen.addProperty("source", source);
                JsonObject pre = new JsonObject();
                pre.add("chunk_gen", chunkGen);
                crash.add("pre_crash", pre);
                CrashClassifier.Classified out = CrashClassifier.classifyFull(crash,
                        CrashClassifier.ClassifyContext.empty());
                String label = source + "/" + (variant == 0 ? "synthetic" : "golden");
                assertEquals("crash.watchdog.pregen", out.ruleId(), label);
                assertEquals("watchdog_pregen", out.classification().failureKind(), label);
            }
        }
    }

    @Test
    void pairWithin120SetsFollowup() {
        JsonArray near = pair(60);
        JsonObject follow = near.get(1).getAsJsonObject();
        assertEquals("watchdog_followup", follow.get("failure_kind").getAsString());
        assertEquals("crash.watchdog.followup", follow.get("rule_id").getAsString());
        assertEquals("builtin", follow.get("matched_pack_id").getAsString());
        assertEquals(near.get(0).getAsJsonObject().get("incident_id").getAsString(),
                follow.get("incident_id").getAsString());

        JsonObject farFollow = pair(121).get(1).getAsJsonObject();
        assertEquals("watchdog", farFollow.get("failure_kind").getAsString());
        assertFalse(farFollow.has("rule_id"));
        assertFalse(farFollow.has("matched_pack_id"));
        assertFalse(farFollow.has("incident_id"));
    }

    @Test
    void drPairMatchesJava() throws Exception {
        try {
            Process probe = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            probe.getInputStream().readAllBytes();
            probe.waitFor(20, TimeUnit.SECONDS);
        } catch (IOException e) {
            Assumptions.abort("node is not on the path: the DR pairing check is skipped");
            return;
        }
        for (int gap : new int[] {60, 121}) {
            JsonArray java = pair(gap);
            JsonArray dr = runDr(rows(gap));
            if (gap == 60) {
                assertEquals("crash.watchdog.followup", dr.get(1).getAsJsonObject().get("rule_id").getAsString());
            }
            for (int i = 0; i < 2; i++) {
                JsonObject j = java.get(i).getAsJsonObject();
                JsonObject d = dr.get(i).getAsJsonObject();
                for (String key : new String[] {"failure_kind", "rule_id", "matched_pack_id", "incident_id", "paired_primary_file"}) {
                    assertEquals(j.has(key) ? j.get(key).getAsString() : null,
                            d.has(key) ? d.get(key).getAsString() : null,
                            "gap " + gap + " row " + i + " " + key);
                }
            }
        }
    }

    private static JsonArray rows(int gapSeconds) {
        JsonArray rows = new JsonArray();
        JsonObject primary = new JsonObject();
        primary.addProperty("file", "crash-a.txt");
        primary.addProperty("time", "2026-06-03T15:00:00Z");
        primary.addProperty("failure_kind", "mod_runtime");
        rows.add(primary);
        JsonObject wd = new JsonObject();
        wd.addProperty("file", "crash-b.txt");
        wd.addProperty("time", Instant.parse("2026-06-03T15:00:00Z").plusSeconds(gapSeconds).toString());
        wd.addProperty("failure_kind", "watchdog");
        wd.addProperty("exception", WATCHDOG_EXC);
        rows.add(wd);
        return rows;
    }

    private static JsonArray pair(int gapSeconds) {
        JsonArray rows = rows(gapSeconds);
        IncidentChainBuilder.link(rows);
        return rows;
    }

    private static JsonArray runDr(JsonArray rows) throws Exception {
        java.util.Optional<Path> found = findRepoFile(Path.of("").toAbsolutePath(), "tools/dr-link-incidents-probe.mjs");
        Assumptions.assumeTrue(found.isPresent(), "tools/ is not in this tree");
        Path script = found.get();
        Process p = new ProcessBuilder("node", script.toString()).start();
        p.getOutputStream().write(rows.toString().getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), err);
        return JsonParser.parseString(out).getAsJsonArray();
    }

    /** The source of one function: from its opening brace to the matching closing brace. */
    private static String functionBody(String src, int def) {
        int open = src.indexOf('{', def);
        assertTrue(open > 0, "no body");
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char ch = src.charAt(i);
            if (ch == '{') {
                depth++;
            } else if (ch == '}' && --depth == 0) {
                return src.substring(def, i + 1);
            }
        }
        throw new AssertionError("unbalanced body");
    }

    static java.util.Optional<Path> findRepoFile(Path from, String rel) {
        for (Path dir = from; dir != null; dir = dir.getParent()) {
            Path f = dir.resolve(rel);
            if (Files.isRegularFile(f)) {
                return java.util.Optional.of(f);
            }
        }
        return java.util.Optional.empty();
    }

    /** The file under the nearest folder above the working directory that has it, or null. */
    private static Path findRepoFile(String rel) {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path f = dir.resolve(rel);
            if (Files.isRegularFile(f)) {
                return f;
            }
        }
        return null;
    }

    private static Path repoFile(String rel) {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path f = dir.resolve(rel);
            if (Files.isRegularFile(f)) {
                return f;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("not found: " + rel);
    }

    @Test
    void findsNothingWhenToolsAreAbsent(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        Files.writeString(temp.resolve("settings.gradle"), "");
        assertTrue(findRepoFile(temp, "tools/dr-link-incidents-probe.mjs").isEmpty());
        assertTrue(findRepoFile(temp.resolve("nowhere"), "tools/does-not-exist-r63.mjs").isEmpty());
    }
}
