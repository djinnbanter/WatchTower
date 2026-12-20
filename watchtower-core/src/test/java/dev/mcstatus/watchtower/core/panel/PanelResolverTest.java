package dev.mcstatus.watchtower.core.panel;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PanelResolverTest {

    @TempDir
    Path temp;

    @Test
    void craftyFromServerLayout() throws Exception {
        Path craftyRoot = temp.resolve("crafty-4");
        Path serverDir = craftyRoot.resolve("servers/uuid-1");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("app"));
        Files.writeString(craftyRoot.resolve("app/main.py"), "# crafty\n");

        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("crafty", info.panelId());
        assertEquals(craftyRoot.toString(), info.panelRoot());
        assertTrue(info.lifecycleSupported());
        assertTrue(info.hasPanelDaemon());
    }

    @Test
    void craftyRootIsParentOfServersNotApp() throws Exception {
        Path craftyRoot = temp.resolve("var/opt/minecraft/crafty/crafty-4");
        Path serverDir = craftyRoot.resolve("servers/00000000-0000-0000-0000-000000000001");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("logs"));
        Files.writeString(craftyRoot.resolve("logs/audit.log"), "");

        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("crafty", info.panelId());
        assertEquals(craftyRoot.toString(), info.panelRoot());
    }

    @Test
    void pterodactylVolumesLayout() throws Exception {
        Path root = temp.resolve("pterodactyl");
        Path serverDir = root.resolve("volumes/uuid-1");
        Files.createDirectories(serverDir);
        Map<String, String> conf = Map.of(
                "PANEL", "auto",
                "PTERO_ROOT", root.toString()
        );
        PanelInfo info = resolve(conf, serverDir);
        assertEquals("pterodactyl", info.panelId());
        assertEquals(root.toString(), info.panelRoot());
        assertTrue(info.hasPanelDaemon());
    }

    @Test
    void pelicanVolumesLayout() throws Exception {
        Path root = temp.resolve("pelican");
        Path serverDir = root.resolve("volumes/uuid-2");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of(
                "PANEL", "auto",
                "PELICAN_ROOT", root.toString()
        ), serverDir);
        assertEquals("pelican", info.panelId());
    }

    @Test
    void pufferPanelServersLayout() throws Exception {
        Path root = temp.resolve("pufferpanel");
        Path serverDir = root.resolve("servers/1");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("pufferpanel", info.panelId());
    }

    @Test
    void ampInstancesLayout() throws Exception {
        Path ampData = temp.resolve("home/amp/.ampdata");
        Path serverDir = ampData.resolve("Instances/MyServer");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("amp", info.panelId());
        assertEquals(ampData.toString(), info.panelRoot());
    }

    /** AMP pack, 25 Nov 2026: the folder is lowercase "instances", the pack said Panel: none. */
    @Test
    void ampLowercaseInstancesPathIsDetected() {
        Path ampData = temp.resolve("home/amp/.ampdata");
        Path serverDir = ampData.resolve("instances/Minecraft02/Minecraft");
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("amp", info.panelId());
        assertEquals(ampData.toString(), info.panelRoot());
    }

    @Test
    void ampCubecodersInstallPathIsDetected() {
        Path root = temp.resolve("opt/cubecoders/amp");
        Path serverDir = root.resolve("instances/Minecraft02/Minecraft");
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("amp", info.panelId());
        assertEquals(root.toString(), info.panelRoot());
    }

    @Test
    void anInstancesFolderAloneIsNotAmp() {
        Path serverDir = temp.resolve("home/someone/instances/Minecraft02/Minecraft");
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertFalse("amp".equals(info.panelId()), info.panelId());
    }

    @Test
    void forcedAmpWithOverride() throws Exception {
        Path ampData = temp.resolve("custom/.ampdata");
        Files.createDirectories(ampData.resolve("Instances/srv"));
        PanelInfo info = resolve(Map.of(
                "PANEL", "amp",
                "AMP_ROOT", ampData.toString()
        ), temp.resolve("unrelated/server"));
        assertEquals("amp", info.panelId());
        assertEquals(ampData.toString(), info.panelRoot());
    }

    @Test
    void multicraftServersLayout() throws Exception {
        Path root = temp.resolve("multicraft");
        Path serverDir = root.resolve("servers/1");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of(
                "PANEL", "auto",
                "MULTICRAFT_ROOT", root.toString()
        ), serverDir);
        assertEquals("multicraft", info.panelId());
    }

    @Test
    void mcsManagerRoot() throws Exception {
        Path root = temp.resolve("mcsmanager");
        Path serverDir = root.resolve("data/servers/s1");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of(
                "PANEL", "auto",
                "MCSM_ROOT", root.toString()
        ), serverDir);
        assertEquals("mcsmanager", info.panelId());
    }

    @Test
    void mineosServersLayout() throws Exception {
        Path serversRoot = temp.resolve("var/games/minecraft/servers");
        Path serverDir = serversRoot.resolve("survival");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("mineos", info.panelId());
    }

    @Test
    void dockerPathHeuristic() throws Exception {
        Path serverDir = temp.resolve("docker/containers/abc/data");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("docker", info.panelId());
        assertFalse(info.hasPanelDaemon());
    }

    @Test
    void nativeFallback() throws Exception {
        Path serverDir = temp.resolve("opt/minecraft");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("none", info.panelId());
        assertFalse(info.hasPanelDaemon());
    }

    @Test
    void panelNoneSkipsDetection() throws Exception {
        Path craftyRoot = temp.resolve("crafty-4");
        Path serverDir = craftyRoot.resolve("servers/uuid");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("app"));
        Files.writeString(craftyRoot.resolve("app/main.py"), "# crafty\n");

        PanelInfo info = resolve(Map.of("PANEL", "none"), serverDir);
        assertEquals("none", info.panelId());
    }

    @Test
    void forcedCraftyMissingLayoutIsUnknown() throws Exception {
        Path serverDir = temp.resolve("plain/server");
        Files.createDirectories(serverDir);
        PanelInfo info = resolve(Map.of("PANEL", "crafty"), serverDir);
        assertEquals("unknown", info.panelId());
    }

    @Test
    void invalidPanelModeIsUnknown() throws Exception {
        PanelInfo info = resolve(Map.of("PANEL", "not-a-panel"), temp.resolve("srv"));
        assertEquals("unknown", info.panelId());
    }

    @Test
    void craftyBeatsLowerPriorityWhenLayoutMatches() throws Exception {
        Path craftyRoot = temp.resolve("crafty-4");
        Path serverDir = craftyRoot.resolve("servers/uuid");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("app"));
        Files.writeString(craftyRoot.resolve("app/main.py"), "# crafty\n");

        PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("crafty", info.panelId());
    }

    @Test
    void craftyAuditLifecycleWhenRootResolved() throws Exception {
        Path craftyRoot = temp.resolve("crafty-4");
        Path serverDir = craftyRoot.resolve("servers/uuid");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("app"));
        Files.writeString(craftyRoot.resolve("app/main.py"), "# crafty\n");
        Files.createDirectories(craftyRoot.resolve("logs"));
        String auditLine = """
                {"time":"2026-06-16 10:00:00,000","log_msg":"start_server for uuid"}
                """;
        Files.writeString(craftyRoot.resolve("logs/audit.log"), auditLine, StandardCharsets.UTF_8);

        PanelInfo panel = resolve(Map.of("PANEL", "auto"), serverDir);
        assertEquals("crafty", panel.panelId());

        Map<String, String> env = new HashMap<>();
        env.put("CRAFTY_APP", panel.panelRoot());
        env.put("SERVER_DIR", serverDir.toString());
        ReportConfig config = ReportConfig.fromMap(env);

        JsonObject staging = new JsonObject();
        staging.add("optional", new JsonObject());
        staging.add("events", new com.google.gson.JsonArray());
        double cutoff = 0;
        CraftyCollector.scanCraftyAudit(staging, cutoff, config);

        JsonObject optional = staging.getAsJsonObject("optional");
        assertTrue(optional.has("crafty_commands"), "expected crafty_commands from audit.log");
        assertTrue(optional.has("panel_command_counts"));
    }

    @Test
    void briefUnknownPanelDoesNotShowDown() {
        JsonObject staging = PanelBriefFixtures.baseStaging("unknown", false);
        String brief = ReportPipeline.writeBrief(ReportPipeline.buildFacts(staging, limits()));
        assertTrue(brief.contains("Panel: unknown"));
        assertTrue(brief.contains("Panel: unknown") || brief.contains("AT A GLANCE"));
        int glanceIdx = brief.indexOf("AT A GLANCE");
        String glanceSection = brief.substring(glanceIdx, Math.min(brief.length(), glanceIdx + 200));
        assertTrue(glanceSection.contains("unknown"), "AT A GLANCE should show unknown, not DOWN");
        assertFalse(glanceSection.contains("Panel: DOWN"));
    }

    @Test
    void unknownPanelRaisesNothing() {
        JsonObject down = PanelBriefFixtures.baseStaging("crafty", false);
        JsonObject downFacts = ReportPipeline.buildFacts(down, limits());
        assertTrue(hasIssue(downFacts, "issue.panel.down"), "a known-down panel raises the row");

        JsonObject unknown = PanelBriefFixtures.baseStaging("crafty", false);
        unknown.getAsJsonObject("flags").remove("panel_running");
        unknown.getAsJsonObject("flags").addProperty("panel_running_unknown", true);
        JsonObject facts = ReportPipeline.buildFacts(unknown, limits());
        assertFalse(hasIssue(facts, "issue.panel.down"), "an unprobed panel raises no panel-down row");
        assertFalse(facts.getAsJsonObject("health").has("panel_running"),
                "health.panel_running is left out when the panel state is unknown");
    }

    private static boolean hasIssue(JsonObject facts, String id) {
        for (com.google.gson.JsonElement el : facts.getAsJsonArray("issues")) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return true;
            }
        }
        return false;
    }

    @Test
    void briefNonePanelShowsNa() {
        JsonObject staging = PanelBriefFixtures.baseStaging("none", false);
        String brief = ReportPipeline.writeBrief(ReportPipeline.buildFacts(staging, limits()));
        int glanceIdx = brief.indexOf("AT A GLANCE");
        String glanceSection = brief.substring(glanceIdx, Math.min(brief.length(), glanceIdx + 200));
        assertTrue(glanceSection.contains("n/a"));
        assertFalse(brief.contains("Panel process:"));
    }

    @Test
    void briefPterodactylDownWhenDaemonBacked() {
        JsonObject staging = PanelBriefFixtures.baseStaging("pterodactyl", false);
        String brief = ReportPipeline.writeBrief(ReportPipeline.buildFacts(staging, limits()));
        assertTrue(brief.contains("Panel process: NOT RUNNING"));
        int glanceIdx = brief.indexOf("AT A GLANCE");
        String glanceSection = brief.substring(glanceIdx, Math.min(brief.length(), glanceIdx + 200));
        assertTrue(glanceSection.contains("DOWN"));
    }

    @Test
    void unknownIsNotDown() throws Exception {
        Path craftyRoot = temp.resolve("crafty-4");
        Path serverDir = craftyRoot.resolve("servers/uuid-1");
        Files.createDirectories(serverDir);
        Files.createDirectories(craftyRoot.resolve("app"));
        Files.writeString(craftyRoot.resolve("app/main.py"), "# crafty\n");
        dev.mcstatus.watchtower.core.fs.ProcessRunner before = dev.mcstatus.watchtower.core.fs.ProcessRunner.shared();
        try {
            dev.mcstatus.watchtower.core.fs.ProcessRunner.useShared(
                    new dev.mcstatus.watchtower.core.fs.ProcessRunner(null, ProcessChecksTest.missing()));
            PanelInfo info = resolve(Map.of("PANEL", "auto"), serverDir);
            assertFalse(info.panelRunning());
            assertFalse(info.panelRunningKnown());
        } finally {
            dev.mcstatus.watchtower.core.fs.ProcessRunner.useShared(before);
        }
    }

    private static PanelInfo resolve(Map<String, String> conf, Path serverDir) {
        Map<String, String> map = new HashMap<>(conf);
        return PanelResolver.resolve(map, serverDir);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
