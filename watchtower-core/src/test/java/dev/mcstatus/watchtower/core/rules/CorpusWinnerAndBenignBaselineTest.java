package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.SilentFailSignatures;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Wave 0 baseline harness: pins all recorded rulebook crash winners and ensures
 * healthy NeoForge 1.21.1 server logs produce zero false crashes or warning/critical alerts.
 */
class CorpusWinnerAndBenignBaselineTest {

    @Test
    void allRecordedCrashSamplesPinExpectedRuleAndCategory() throws Exception {
        Path expectedPath = rootDir().resolve("samples/rulebook-conformance/narrator-expected.json");
        JsonObject expectedAll = JsonParser.parseString(
                Files.readString(expectedPath, StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(expectedAll.size() > 100, "expected full crash sample corpus (> 100 entries)");

        for (String name : expectedAll.keySet()) {
            JsonObject entry = expectedAll.getAsJsonObject(name);
            JsonObject row = entry.getAsJsonObject("row").deepCopy();
            JsonArray mods = entry.has("mods") && entry.get("mods").isJsonArray()
                    ? entry.getAsJsonArray("mods")
                    : new JsonArray();
            boolean bootFailed = entry.has("boot_failed") && entry.get("boot_failed").getAsBoolean();
            CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                    mods, MixinConfigIndex.fromMods(mods), bootFailed, null);

            CrashClassifier.Classified out = CrashClassifier.classifyFull(row, ctx);

            String expectedRule = entry.has("rule_id") && !entry.get("rule_id").isJsonNull()
                    ? entry.get("rule_id").getAsString()
                    : null;
            assertEquals(expectedRule, out.ruleId(), "Winner changed for " + name);
            if (entry.has("category") && !entry.get("category").isJsonNull()) {
                assertEquals(entry.get("category").getAsString(), out.classification().category(),
                        "Category changed for " + name);
            }
            if (entry.has("failure_kind") && !entry.get("failure_kind").isJsonNull()) {
                assertEquals(entry.get("failure_kind").getAsString(), out.classification().failureKind(),
                        "Failure kind changed for " + name);
            }
        }
    }

    @Test
    void benignServerLogsRaiseZeroCrashesAndZeroHighSeverityIssues() throws Exception {
        assertTrue(RulebookService.builtinBook().rules().size() > 100);
        for (String name : List.of(
                "clean-neoforge-boot.log",
                "clean-player-session.log",
                "benign-mixin-warn-probe.log",
                "benign-single-startup-lag.log",
                "benign-libflite-narrator.log")) {
            try (InputStream in = getClass().getResourceAsStream("/benign-logs/" + name)) {
                assertNotNull(in, "Missing benign log resource: " + name);
                List<String> lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
                assertTrue(LogFatalCrash.builtin().fromBootWindow(lines, true, false).isEmpty(),
                        "False fatal crash on " + name);
                LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan();
                List<LogKnownIssues.Hit> hits = new ArrayList<>();
                for (String line : lines) {
                    assertNull(SilentFailSignatures.match(line),
                            "False silent-fail on " + name + ": " + line);
                    hits.addAll(scan.line(line));
                }
                hits.addAll(scan.finish());
                assertTrue(hits.stream().noneMatch(h -> !"info".equals(h.severity())),
                        "False warning/critical hit on " + name + ": " + hits);
            }
        }
    }

    /**
     * LL5: each crash patch keeps a positive sample and a near-miss in the recorded corpus, so the winner check above
     * covers them. A near-miss records no winner or a different one.
     */
    @Test
    void ll5CrashPatchesKeepTheirSamples() throws Exception {
        JsonObject expectedAll = JsonParser.parseString(Files.readString(
                rootDir().resolve("samples/rulebook-conformance/narrator-expected.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        String[][] pairs = {
                {"crash-watchdog-pregen.json", "crash.watchdog.fired", "crash-watchdog-followup.json"},
                {"crash-host-native-library-sable.json", "crash.host.native-library-sable", "crash-host-native-library-near-miss.json"},
                {"crash-host-port-in-use.json", "crash.host.port-in-use", "crash-host-port-in-use-near-miss.json"},
                {"crash-mod-load-config-early.json", "crash.mod.load-config", "crash-mod-load-config-early-near-miss.json"},
                {"crash-mod-worldgen-feature-cycle.json", "crash.mod.worldgen-feature-cycle",
                        "crash-mod-worldgen-feature-cycle-near-miss.json"},
                {"crash-platform-jpms-split-package.json", "crash.platform.jpms-split-package",
                        "crash-platform-jpms-split-package-near-miss.json"},
                {"crash-platform-mismatch-asm-66.json", "crash.platform.mismatch", "crash-platform-mismatch-asm-65.json"},
                {"crash-platform-mismatch-requires-java.json", "crash.platform.mismatch", "crash-platform-mismatch-asm-65.json"},
                {"crash-mod-client-on-server-missing-class.json", "crash.mod.client-on-server",
                        "crash-mod-client-on-server-caught-near-miss.json"},
                {"crash-intdyn-unbound.json", "crash.mod.intdyn-unbound", "crash-mod-worldgen-feature-cycle.json"},
        };
        for (String[] p : pairs) {
            assertTrue(expectedAll.has(p[0]), "missing positive sample " + p[0]);
            assertTrue(expectedAll.has(p[2]), "missing near-miss sample " + p[2]);
            assertEquals(p[1], ruleOf(expectedAll.getAsJsonObject(p[0])), "positive " + p[0]);
            String near = ruleOf(expectedAll.getAsJsonObject(p[2]));
            assertTrue(!p[1].equals(near), "near-miss " + p[2] + " must not win " + p[1]);
        }
    }

    /** LL5 log patches (7, 13, 14): each item hits its own line and not the near-miss line. */
    @Test
    void ll5LogPatchesHitTheirLinesAndSkipNearMisses() {
        String err = "[01Dec2026 10:00:00.000] [Server thread/ERROR] [net.minecraft.server.Foo/]: ";
        String kube = "[01Dec2026 10:00:00.000] [Server thread/%s] [KubeJS Server/]: KubeRecipe.java#58: Failed to create"
                + " custom recipe from json {\"type\":\"create:mixing\",\"ingredients\":[]}";
        assertTrue(idsOf(String.format(kube, "ERROR")).contains("kubejs-recipe-json"));
        assertTrue(!idsOf(String.format(kube, "INFO")).contains("kubejs-recipe-json"));

        assertTrue(idsOf(err + "Failed to save", "java.lang.IllegalStateException: Value must be within range [1;99]: 0")
                .contains("mc-itemstack-count-range"));
        assertTrue(!idsOf(err + "Failed to save", "java.lang.IllegalStateException: Value must be within range [1;99]: 5")
                .contains("mc-itemstack-count-range"));

        String effect = "java.lang.IllegalStateException: Unregistered holder in ResourceKey[minecraft:root / minecraft:%s]: x";
        assertTrue(idsOf(err + "Failed to save player data", String.format(effect, "mob_effect"))
                .contains("mc-unregistered-mob-effect"));
        assertTrue(!idsOf(err + "Failed to save player data", String.format(effect, "block"))
                .contains("mc-unregistered-mob-effect"));

        String encode = "io.netty.handler.codec.EncoderException: Failed to encode packet 'clientbound/minecraft:%s'";
        assertTrue(idsOf(err + "Error sending packet", String.format(encode, "custom_payload"))
                .contains("netty-payload-disconnect"));
        assertTrue(!idsOf(err + "Error sending packet", String.format(encode, "set_time"))
                .contains("netty-payload-disconnect"));

        String sable = "\tat TRANSFORMER/sable@1.0.4/dev.ryanhcode.sable.network.udp.SableUDPPacketDecoder.decode(S.java:36)";
        assertTrue(idsOf(err + "Exception caught", "Caused by: java.io.IOException: Received an invalid packet ID: 254", sable)
                .contains("sable-udp-flood"));
        assertTrue(!idsOf(err + "Exception caught", "Caused by: java.io.IOException: Received an invalid packet ID: 254",
                "\tat com.example.Other.decode(Other.java:1)").contains("sable-udp-flood"));

        String far = "[01Dec2026 10:00:00.000] [Worker-Main-1/ERROR] [net.minecraft.Util/]: Detected setBlock in a %s chunk [1, -3]";
        assertTrue(idsOf(String.format(far, "far")).contains("worldgen-far-setblock"));
        assertTrue(!idsOf(String.format(far, "near")).contains("worldgen-far-setblock"));

        assertTrue(idsOf("[10:00:00] [Server thread/ERROR]: Plugin GSit v1.10.0 has failed to register events for class x")
                .contains("plugin-error"));
        assertTrue(!idsOf("[10:00:00] [Server thread/INFO]: <bob> Plugin GSit v1.10.0 has failed to register events")
                .contains("plugin-error"));
    }

    private static String ruleOf(JsonObject entry) {
        return entry.has("rule_id") && !entry.get("rule_id").isJsonNull() ? entry.get("rule_id").getAsString() : null;
    }

    private static java.util.Set<String> idsOf(String... lines) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (String line : lines) {
            scan.line(line).forEach(h -> ids.add(h.id()));
        }
        scan.finish().forEach(h -> ids.add(h.id()));
        return ids;
    }

    private static Path rootDir() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++, dir = dir.getParent()) {
            if (Files.exists(dir.resolve("samples/rulebook-conformance"))) {
                return dir;
            }
        }
        fail("repo root not found");
        return null;
    }
}
