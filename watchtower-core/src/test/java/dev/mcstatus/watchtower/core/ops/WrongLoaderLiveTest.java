package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModsInventoryDiff;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R66 T4: the wrong-loader Issue, from real jars in a mods folder through the inventory block to the live rule pass. */
class WrongLoaderLiveTest {

    private static final String FABRIC = "sodium-fabric-0.5.11+mc1.21.jar";
    private static final String QUILT = "lithium-quilt-0.12.jar";
    private static final String MULTI = "jade-multi-15.0.jar";
    private static final String NEO = "jei-neoforge-19.0.jar";
    private static final String RULE = "issue.mod.wrong-loader";
    private static final String FORGE = "somemod-forge-1.21.1-3.0.jar";
    private static final String RULE_FORGE = "issue.mod.wrong-loader-forge";

    @TempDir
    Path server;

    private void jar(String name, String... files) throws IOException {
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        try (OutputStream out = Files.newOutputStream(mods.resolve(name)); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < files.length; i += 2) {
                zip.putNextEntry(new ZipEntry(files[i]));
                zip.write(files[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static String fabricJson(String id) {
        return "{\"schemaVersion\":1,\"id\":\"" + id + "\",\"version\":\"1.0.0\",\"name\":\"" + id + "\"}";
    }

    private static String neoToml(String id) {
        return "modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"" + id
                + "\"\nversion=\"1.0.0\"\ndisplayName=\"" + id + "\"\n";
    }

    private void makeJars() throws IOException {
        jar(FABRIC, "fabric.mod.json", fabricJson("sodium"));
        jar(QUILT, "quilt.mod.json", "{\"schema_version\":1,\"quilt_loader\":{\"id\":\"lithium\",\"version\":\"0.12\"}}");
        jar(MULTI, "fabric.mod.json", fabricJson("jade"), "META-INF/neoforge.mods.toml", neoToml("jade"));
        jar(NEO, "META-INF/neoforge.mods.toml", neoToml("jei"));
    }

    private JsonObject scanCache() {
        JsonArray current = ModsInventoryDiff.buildSnapshot(server.toString(), null, false);
        JsonObject c = cache("{}");
        c.add("mods_inventory", ModsInventoryDiff.buildOpsBlock(current, new JsonArray()));
        return c;
    }

    private static List<IssuesLiveRecord> wrong(List<IssuesLiveRecord> rows) {
        return rows.stream().filter(r -> RULE.equals(r.ruleId())).toList();
    }

    /** AMP pack, 25 Nov 2026: DistantHorizonsApi-7.2.0.jar is a Fabric jar and the server runs Sinytra Connector. */
    @Test
    void noWarningWhenSinytraConnectorIsInstalled() throws Exception {
        jar("DistantHorizonsApi-7.2.0.jar", "fabric.mod.json", fabricJson("distanthorizonsapi"));
        jar("Connector-2.0.0-beta.9+1.21.1.jar", "META-INF/neoforge.mods.toml", neoToml("connectormod"));
        List<IssuesLiveRecord> rows = wrong(raise(scanCache(), List.of(), LiveRuleSupport.withConf(""),
                "2026-11-09T12:00:00Z"));
        assertEquals(0, rows.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
    }

    @Test
    void oneWarningPerFabricOrQuiltJarAndTheIssueResolvesWhenItIsRemoved() throws Exception {
        makeJars();
        List<IssuesLiveRecord> rows = wrong(raise(scanCache(), List.of(), LiveRuleSupport.withConf(""),
                "2026-11-09T12:00:00Z"));
        assertEquals(2, rows.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
        for (IssuesLiveRecord r : rows) {
            assertEquals("warning", r.severity());
            assertEquals(IssuesLiveSchema.STATUS_OPEN, r.status());
        }
        assertTrue(rows.stream().anyMatch(r -> r.id().equals(RULE + "." + IssueIdMoves.segment(FABRIC))));
        assertTrue(rows.stream().anyMatch(r -> r.id().equals(RULE + "." + IssueIdMoves.segment(QUILT))));
        assertTrue(rows.stream().anyMatch(r -> r.message().contains("`" + FABRIC + "`")), "names the jar file");
        assertFalse(rows.stream().anyMatch(r -> r.id().contains(IssueIdMoves.segment(MULTI))));
        assertFalse(rows.stream().anyMatch(r -> r.id().contains(IssueIdMoves.segment(NEO))));

        Files.delete(server.resolve("mods").resolve(FABRIC));
        List<IssuesLiveRecord> ledger = raise(scanCache(), rows, LiveRuleSupport.withConf(""), "2026-11-09T12:05:00Z");
        IssuesLiveRecord fabric = ledger.stream().filter(r -> r.id().endsWith(IssueIdMoves.segment(FABRIC)))
                .findFirst().orElseThrow();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, fabric.status(), "hold-down: still open on the first clear pass");
        ledger = raise(scanCache(), ledger, LiveRuleSupport.withConf(""), "2026-11-09T12:10:00Z");
        ledger = raise(scanCache(), ledger, LiveRuleSupport.withConf(""), "2026-11-09T12:15:00Z");
        fabric = ledger.stream().filter(r -> r.id().endsWith(IssueIdMoves.segment(FABRIC))).findFirst().orElseThrow();
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, fabric.status());
        IssuesLiveRecord quilt = ledger.stream().filter(r -> r.id().endsWith(IssueIdMoves.segment(QUILT)))
                .findFirst().orElseThrow();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, quilt.status());
    }

    // RFC E7: a Forge-only jar gets its own row, and Sinytra Connector does not hide it (it bridges Fabric jars only).
    @Test
    void forgeJarRaisesItsOwnRowEvenWithConnector() throws Exception {
        jar(FORGE, "META-INF/mods.toml", neoToml("somemod"));
        jar("Connector-2.0.0-beta.9+1.21.1.jar", "META-INF/neoforge.mods.toml", neoToml("connectormod"));
        List<IssuesLiveRecord> all = raise(scanCache(), List.of(), LiveRuleSupport.withConf(""), "2026-11-09T12:00:00Z");
        List<IssuesLiveRecord> forge = all.stream().filter(r -> RULE_FORGE.equals(r.ruleId())).toList();
        assertEquals(1, forge.size(), all.stream().map(IssuesLiveRecord::id).toList().toString());
        assertEquals("warning", forge.get(0).severity());
        assertEquals(0, wrong(all).size());
    }

    @Test
    void jarWithBothTomlsRaisesNothing() throws Exception {
        jar(NEO, "META-INF/mods.toml", neoToml("jei"), "META-INF/neoforge.mods.toml", neoToml("jei"));
        List<IssuesLiveRecord> all = raise(scanCache(), List.of(), LiveRuleSupport.withConf(""), "2026-11-09T12:00:00Z");
        assertEquals(0, all.stream().filter(r -> RULE_FORGE.equals(r.ruleId()) || RULE.equals(r.ruleId())).count());
    }

    @Test
    void twoFabricJarsOfOneModEachWarn() throws Exception {
        jar("sodium-fabric-1.jar", "fabric.mod.json", fabricJson("sodium"));
        jar("sodium-fabric-2.jar", "fabric.mod.json", fabricJson("sodium"));
        List<IssuesLiveRecord> rows = wrong(raise(scanCache(), List.of(), LiveRuleSupport.withConf(""),
                "2026-11-09T12:00:00Z"));
        assertEquals(2, rows.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
        assertTrue(rows.stream().anyMatch(r -> r.id().equals(RULE + "." + IssueIdMoves.segment("sodium-fabric-1.jar"))));
        assertTrue(rows.stream().anyMatch(r -> r.id().equals(RULE + "." + IssueIdMoves.segment("sodium-fabric-2.jar"))));
    }

    @Test
    void aFabricJarStillWarnsBesideANeoForgeJarOfTheSameId() throws Exception {
        jar("aaa-sodium-neoforge-1.jar", "META-INF/neoforge.mods.toml", neoToml("sodium"));
        jar("sodium-fabric-1.jar", "fabric.mod.json", fabricJson("sodium"));
        List<IssuesLiveRecord> rows = wrong(raise(scanCache(), List.of(), LiveRuleSupport.withConf(""),
                "2026-11-09T12:00:00Z"));
        assertEquals(1, rows.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
        assertTrue(rows.get(0).id().equals(RULE + "." + IssueIdMoves.segment("sodium-fabric-1.jar")));
    }

    @Test
    void aSoftDisabledFabricJarGivesNoWarning() throws Exception {
        jar("sodium-fabric-1.jar.disabled", "fabric.mod.json", fabricJson("sodium"));
        List<IssuesLiveRecord> rows = wrong(raise(scanCache(), List.of(), LiveRuleSupport.withConf(""),
                "2026-11-09T12:00:00Z"));
        assertEquals(0, rows.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
    }

    @Test
    void aMissingInventoryBlockHoldsTheIssue() throws Exception {
        makeJars();
        List<IssuesLiveRecord> ledger = wrong(raise(scanCache(), List.of(), LiveRuleSupport.withConf(""),
                "2026-11-09T12:00:00Z"));
        JsonObject noBlock = cache("{}");
        for (int i = 1; i <= 5; i++) {
            ledger = raise(noBlock, ledger, LiveRuleSupport.withConf(""), "2026-11-09T12:" + (10 + i * 5) + ":00Z");
        }
        List<IssuesLiveRecord> wrongRows = wrong(ledger);
        assertEquals(2, wrongRows.size());
        for (IssuesLiveRecord r : wrongRows) {
            assertEquals(IssuesLiveSchema.STATUS_OPEN, r.status(), "no input block: held, not resolved");
        }
    }

    @Test
    void theRuleReadsTheInventoryBlock() {
        IssuesLiveRecord probe = IssuesLiveRecord.builder().id(RULE).key(RULE).ruleId(RULE).ruleSource("builtin").build();
        assertEquals("mods_inventory", IssueKeys.find(probe).orElseThrow().inputBlock());
    }
}
