package dev.mcstatus.watchtower.core.collect.mods;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModUpdateRequirementsCheckerTest {

    @TempDir
    Path temp;

    private static final ModUpdateRequirementsChecker.RuntimeVersions RUNTIME =
            ModUpdateRequirementsChecker.RuntimeVersions.of("1.21.1", "21.1.233");

    @Test
    void ampFourCasesAreRefusedWithPlainMessages() throws Exception {
        Path modsDir = Files.createDirectories(temp.resolve("amp-fail/mods"));
        Path stageDir = Files.createDirectories(temp.resolve("amp-fail/stage"));

        writeJar(modsDir.resolve("sophisticatedcore-1.21.1-1.5.31.jar"),
                toml("sophisticatedcore", "Sophisticated Core", "1.5.31", ""));
        writeJar(modsDir.resolve("moonlight-1.21.1-3.8.2.jar"),
                toml("moonlight", "Moonlight Lib", "1.21.1-3.8.2", ""));
        writeJar(modsDir.resolve("blueprint-1.21.1-8.2.0.jar"),
                toml("blueprint", "Blueprint", "8.2.0", ""));
        writeJar(modsDir.resolve("sophisticatedbackpacks-1.21.1-3.25.0.jar"),
                toml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.25.0", ""));
        writeJar(modsDir.resolve("supplementaries-1.21-3.1.10.jar"),
                toml("supplementaries", "Supplementaries", "1.21.1-3.1.10", ""));
        writeJar(modsDir.resolve("amendments-1.21-2.1.1.jar"),
                toml("amendments", "Amendments", "1.21-2.1.1", ""));
        writeJar(modsDir.resolve("woodworks-1.21.1-4.0.0.jar"),
                toml("woodworks", "Woodworks", "4.0.0", ""));

        Path sbNew = writeJar(stageDir.resolve("sophisticatedbackpacks-1.21.1-3.26.27.jar"),
                toml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.26.27",
                        dep("sophisticatedcore", "required", "[1.5.47,)")));
        Path supNew = writeJar(stageDir.resolve("supplementaries-1.21-4.1.7.jar"),
                toml("supplementaries", "Supplementaries", "1.21.1-4.1.7",
                        dep("moonlight", "required", "[1.21.1-3.9.0,)")));
        Path amNew = writeJar(stageDir.resolve("amendments-1.21-2.3.6.jar"),
                toml("amendments", "Amendments", "1.21-2.3.6",
                        dep("moonlight", "required", "[1.21.1-3.8.7,)")));
        Path wwNew = writeJar(stageDir.resolve("woodworks-1.21.1-4.1.0.jar"),
                toml("woodworks", "Woodworks", "4.1.0",
                        dep("blueprint", "required", "[8.2.4,8.3)")));

        List<ModJarMetadataReader.ModEntry> installed = ModJarMetadataReader.readFromModsDir(temp.resolve("amp-fail").toString());
        List<ModUpdateRequirementsChecker.StagedUpdate> staged = List.of(
                new ModUpdateRequirementsChecker.StagedUpdate("sophisticatedbackpacks", "Sophisticated Backpacks", "sophisticatedbackpacks-1.21.1-3.25.0.jar", "3.26.27", sbNew),
                new ModUpdateRequirementsChecker.StagedUpdate("supplementaries", "Supplementaries", "supplementaries-1.21-3.1.10.jar", "1.21.1-4.1.7", supNew),
                new ModUpdateRequirementsChecker.StagedUpdate("amendments", "Amendments", "amendments-1.21-2.1.1.jar", "1.21-2.3.6", amNew),
                new ModUpdateRequirementsChecker.StagedUpdate("woodworks", "Woodworks", "woodworks-1.21.1-4.0.0.jar", "4.1.0", wwNew)
        );

        var result = ModUpdateRequirementsChecker.check(installed, staged, RUNTIME, Map.of());
        assertFalse(result.ok());
        assertEquals(4, result.problems().size(), result.problems().toString());
        List<String> msgs = result.problems().stream().map(ModUpdateRequirementsChecker.Problem::message).toList();
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Sophisticated Backpacks 3.26.27 needs Sophisticated Core 1.5.47 or newer. You have 1.5.31.")), msgs.toString());
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Supplementaries 1.21.1-4.1.7 needs Moonlight Lib 1.21.1-3.9.0 or newer. You have 1.21.1-3.8.2.")), msgs.toString());
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Amendments 1.21-2.3.6 needs Moonlight Lib 1.21.1-3.8.7 or newer. You have 1.21.1-3.8.2.")), msgs.toString());
        assertTrue(msgs.stream().anyMatch(m -> m.contains("Woodworks 4.1.0 needs Blueprint 8.2.4 or newer (before 8.3). You have 8.2.0.")), msgs.toString());
    }

    @Test
    void ampBatchWithMatchingLibrariesPasses() throws Exception {
        Path modsDir = Files.createDirectories(temp.resolve("amp-pass/mods"));
        Path stageDir = Files.createDirectories(temp.resolve("amp-pass/stage"));

        writeJar(modsDir.resolve("sophisticatedcore-1.21.1-1.5.31.jar"),
                toml("sophisticatedcore", "Sophisticated Core", "1.5.31", ""));
        writeJar(modsDir.resolve("moonlight-1.21.1-3.8.2.jar"),
                toml("moonlight", "Moonlight Lib", "1.21.1-3.8.2", ""));
        writeJar(modsDir.resolve("blueprint-1.21.1-8.2.0.jar"),
                toml("blueprint", "Blueprint", "8.2.0", ""));
        writeJar(modsDir.resolve("sophisticatedbackpacks-1.21.1-3.25.0.jar"),
                toml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.25.0", ""));
        writeJar(modsDir.resolve("supplementaries-1.21-3.1.10.jar"),
                toml("supplementaries", "Supplementaries", "1.21.1-3.1.10", ""));
        writeJar(modsDir.resolve("amendments-1.21-2.1.1.jar"),
                toml("amendments", "Amendments", "1.21-2.1.1", ""));
        writeJar(modsDir.resolve("woodworks-1.21.1-4.0.0.jar"),
                toml("woodworks", "Woodworks", "4.0.0", ""));

        List<ModUpdateRequirementsChecker.StagedUpdate> staged = List.of(
                new ModUpdateRequirementsChecker.StagedUpdate("sophisticatedbackpacks", "Sophisticated Backpacks", "sophisticatedbackpacks-1.21.1-3.25.0.jar", "3.26.27",
                        writeJar(stageDir.resolve("sb.jar"), toml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.26.27", dep("sophisticatedcore", "required", "[1.5.47,)")))),
                new ModUpdateRequirementsChecker.StagedUpdate("supplementaries", "Supplementaries", "supplementaries-1.21-3.1.10.jar", "1.21.1-4.1.7",
                        writeJar(stageDir.resolve("sup.jar"), toml("supplementaries", "Supplementaries", "1.21.1-4.1.7", dep("moonlight", "required", "[1.21.1-3.9.0,)")))),
                new ModUpdateRequirementsChecker.StagedUpdate("amendments", "Amendments", "amendments-1.21-2.1.1.jar", "1.21-2.3.6",
                        writeJar(stageDir.resolve("am.jar"), toml("amendments", "Amendments", "1.21-2.3.6", dep("moonlight", "required", "[1.21.1-3.8.7,)")))),
                new ModUpdateRequirementsChecker.StagedUpdate("woodworks", "Woodworks", "woodworks-1.21.1-4.0.0.jar", "4.1.0",
                        writeJar(stageDir.resolve("ww.jar"), toml("woodworks", "Woodworks", "4.1.0", dep("blueprint", "required", "[8.2.4,8.3)")))),
                new ModUpdateRequirementsChecker.StagedUpdate("sophisticatedcore", "Sophisticated Core", "sophisticatedcore-1.21.1-1.5.31.jar", "1.5.47",
                        writeJar(stageDir.resolve("sc.jar"), toml("sophisticatedcore", "Sophisticated Core", "1.5.47", ""))),
                new ModUpdateRequirementsChecker.StagedUpdate("moonlight", "Moonlight Lib", "moonlight-1.21.1-3.8.2.jar", "1.21.1-3.9.0",
                        writeJar(stageDir.resolve("ml.jar"), toml("moonlight", "Moonlight Lib", "1.21.1-3.9.0", ""))),
                new ModUpdateRequirementsChecker.StagedUpdate("blueprint", "Blueprint", "blueprint-1.21.1-8.2.0.jar", "8.2.4",
                        writeJar(stageDir.resolve("bp.jar"), toml("blueprint", "Blueprint", "8.2.4", "")))
        );

        var installed = ModJarMetadataReader.readFromModsDir(temp.resolve("amp-pass").toString());
        var result = ModUpdateRequirementsChecker.check(installed, staged, RUNTIME, Map.of());
        assertTrue(result.ok(), result.problems().toString());
        assertTrue(result.problems().isEmpty());
    }

    @Test
    void neoforgeAndMinecraftMismatchesRefuse() throws Exception {
        Path stageDir = Files.createDirectories(temp.resolve("plat/stage"));
        Path neoBad = writeJar(stageDir.resolve("neo.jar"),
                toml("foo", "Foo", "2.0", dep("neoforge", "required", "[21.1.250,)")));
        var neoRes = ModUpdateRequirementsChecker.check(
                List.of(),
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("foo", "Foo", "foo-1.0.jar", "2.0", neoBad)),
                RUNTIME,
                Map.of());
        assertFalse(neoRes.ok());
        assertEquals("neoforge_mismatch", neoRes.problems().get(0).kind());
        assertTrue(neoRes.problems().get(0).message().contains("NeoForge 21.1.250 or newer")
                && neoRes.problems().get(0).message().contains("21.1.233"), neoRes.problems().get(0).message());

        Path mcBad = writeJar(stageDir.resolve("mc.jar"),
                toml("bar", "Bar", "2.0", dep("minecraft", "required", "[1.21.4,)")));
        var mcRes = ModUpdateRequirementsChecker.check(
                List.of(),
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("bar", "Bar", "bar-1.0.jar", "2.0", mcBad)),
                RUNTIME,
                Map.of());
        assertFalse(mcRes.ok());
        assertEquals("minecraft_mismatch", mcRes.problems().get(0).kind());
        assertTrue(mcRes.problems().get(0).message().contains("Minecraft 1.21.4 or newer")
                && mcRes.problems().get(0).message().contains("1.21.1"), mcRes.problems().get(0).message());
    }

    @Test
    void incompatibleMarkersBlockOnlyWhenMatched() throws Exception {
        Path modsDir = Files.createDirectories(temp.resolve("inc/mods"));
        Path stageDir = Files.createDirectories(temp.resolve("inc/stage"));
        writeJar(modsDir.resolve("badmod-1.5.0.jar"), toml("badmod", "BadMod", "1.5.0", ""));
        var installed = ModJarMetadataReader.readFromModsDir(temp.resolve("inc").toString());

        Path hit = writeJar(stageDir.resolve("hit.jar"),
                toml("foo", "Foo", "2.0", dep("badmod", "incompatible", "[1.0,)")));
        var resHit = ModUpdateRequirementsChecker.check(
                installed,
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("foo", "Foo", "foo-1.0.jar", "2.0", hit)),
                RUNTIME,
                Map.of());
        assertFalse(resHit.ok());
        assertEquals("incompatible", resHit.problems().get(0).kind());
        assertTrue(resHit.problems().get(0).message().contains("Foo 2.0") && resHit.problems().get(0).message().contains("BadMod 1.5.0"));

        Path miss = writeJar(stageDir.resolve("miss.jar"),
                toml("foo", "Foo", "2.0", dep("badmod", "incompatible", "[2.0,)")));
        var resMiss = ModUpdateRequirementsChecker.check(
                installed,
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("foo", "Foo", "foo-1.0.jar", "2.0", miss)),
                RUNTIME,
                Map.of());
        assertTrue(resMiss.ok(), resMiss.problems().toString());
    }

    @Test
    void optionalDiscouragedAndClientOnlyNeverBlock() throws Exception {
        Path stageDir = Files.createDirectories(temp.resolve("opt/stage"));
        String deps = dep("missing_opt", "optional", "[1.0,)")
                + dep("missing_disc", "discouraged", "[1.0,)")
                + dep("missing_client", "required", "[1.0,)", "CLIENT")
                + "[[dependencies.foo]]\nmodId=\"missing_non_mand\"\nmandatory=false\nversionRange=\"[1.0,)\"\n";
        Path staged = writeJar(stageDir.resolve("foo-2.0.jar"), toml("foo", "Foo", "2.0", deps));
        var res = ModUpdateRequirementsChecker.check(
                List.of(),
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("foo", "Foo", "foo-1.0.jar", "2.0", staged)),
                RUNTIME,
                Map.of());
        assertTrue(res.ok(), res.problems().toString());
    }

    @Test
    void runningModWithNoReadableJarCountsAsInstalled() throws Exception {
        Path stageDir = Files.createDirectories(temp.resolve("running/stage"));
        Path staged = writeJar(stageDir.resolve("foo-2.0.jar"),
                toml("foo", "Foo", "2.0", dep("connectorlib", "required", "[1.0,)") + dep("plainlib", "required", "")));
        var update = List.of(new ModUpdateRequirementsChecker.StagedUpdate("foo", "Foo", "foo-1.0.jar", "2.0", staged));

        var ok = ModUpdateRequirementsChecker.check(List.of(), update, RUNTIME,
                Map.of("ConnectorLib", "1.2", "plainlib", "?"));
        assertTrue(ok.ok(), ok.problems().toString());

        var tooOld = ModUpdateRequirementsChecker.check(List.of(), update, RUNTIME,
                Map.of("connectorlib", "0.9", "plainlib", "?"));
        assertFalse(tooOld.ok());
        assertEquals("version_out_of_range", tooOld.problems().get(0).kind());
        assertEquals("connectorlib", tooOld.problems().get(0).targetModId());

        var missing = ModUpdateRequirementsChecker.check(List.of(), update, RUNTIME, Map.of("plainlib", "?"));
        assertFalse(missing.ok());
        assertEquals("missing_mod", missing.problems().get(0).kind());
    }

    @Test
    void runningModWhoseJarIsNowDisabledStillCountsAsMissing() throws Exception {
        Path modsDir = Files.createDirectories(temp.resolve("runningdisabled/mods"));
        Path stageDir = Files.createDirectories(temp.resolve("runningdisabled/stage"));
        writeJar(modsDir.resolve("lib-1.0.jar.disabled"), toml("lib", "Disabled Lib", "1.0", ""));
        var installed = ModJarMetadataReader.readFromModsDir(temp.resolve("runningdisabled").toString());
        Path staged = writeJar(stageDir.resolve("a.jar"), toml("a", "Mod A", "1.0", dep("lib", "required", "[1.0,)")));

        var res = ModUpdateRequirementsChecker.check(
                installed,
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("a", "Mod A", "a-0.jar", "1.0", staged)),
                RUNTIME,
                Map.of("lib", "1.0"));
        assertFalse(res.ok());
        assertEquals("missing_mod", res.problems().get(0).kind());
    }

    @Test
    void reverseDependentCheckEvaluatesPostBatchSet() throws Exception {
        Path modsDir = Files.createDirectories(temp.resolve("rev/mods"));
        Path stageDir = Files.createDirectories(temp.resolve("rev/stage"));
        writeJar(modsDir.resolve("create-6.0.0.jar"), toml("create", "Create", "6.0.0", ""));
        writeJar(modsDir.resolve("createaddition-1.0.jar"),
                toml("createaddition", "Create Crafts & Additions", "1.0",
                        dep("create", "required", "[6.0.0,6.1.0)")));
        var installed = ModJarMetadataReader.readFromModsDir(temp.resolve("rev").toString());

        Path createNew = writeJar(stageDir.resolve("create-6.1.0.jar"), toml("create", "Create", "6.1.0", ""));
        var failRes = ModUpdateRequirementsChecker.check(
                installed,
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("create", "Create", "create-6.0.0.jar", "6.1.0", createNew)),
                RUNTIME,
                Map.of());
        assertFalse(failRes.ok());
        assertEquals("dependent_out_of_range", failRes.problems().get(0).kind());

        Path addonNew = writeJar(stageDir.resolve("createaddition-2.0.jar"),
                toml("createaddition", "Create Crafts & Additions", "2.0",
                        dep("create", "required", "[6.1.0,)")));
        var okRes = ModUpdateRequirementsChecker.check(
                installed,
                List.of(
                        new ModUpdateRequirementsChecker.StagedUpdate("create", "Create", "create-6.0.0.jar", "6.1.0", createNew),
                        new ModUpdateRequirementsChecker.StagedUpdate("createaddition", "Create Crafts & Additions", "createaddition-1.0.jar", "2.0", addonNew)),
                RUNTIME,
                Map.of());
        assertTrue(okRes.ok(), okRes.problems().toString());
    }

    @Test
    void disabledJarsDoNotSatisfyAndNestedJarInJarDoes() throws Exception {
        Path modsDir = Files.createDirectories(temp.resolve("jij/mods"));
        Path stageDir = Files.createDirectories(temp.resolve("jij/stage"));
        writeJar(modsDir.resolve("lib-1.0.jar.disabled"), toml("lib", "Disabled Lib", "1.0", ""));

        byte[] innerJarBytes = jarBytes(toml("nestedlib", "Nested Lib", "2.0", ""));
        Path parentJar = modsDir.resolve("parent-1.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(parentJar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(toml("parent", "Parent", "1.0", "").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("META-INF/jarjar/nestedlib-2.0.jar"));
            zos.write(innerJarBytes);
            zos.closeEntry();
        }
        var installed = ModJarMetadataReader.readFromModsDir(temp.resolve("jij").toString());

        Path needsDisabled = writeJar(stageDir.resolve("a.jar"),
                toml("a", "Mod A", "1.0", dep("lib", "required", "[1.0,)")));
        var resDisabled = ModUpdateRequirementsChecker.check(
                installed,
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("a", "Mod A", "a-0.jar", "1.0", needsDisabled)),
                RUNTIME,
                Map.of());
        assertFalse(resDisabled.ok());
        assertEquals("missing_mod", resDisabled.problems().get(0).kind());

        Path needsNested = writeJar(stageDir.resolve("b.jar"),
                toml("b", "Mod B", "1.0", dep("nestedlib", "required", "[2.0,)")));
        var resNested = ModUpdateRequirementsChecker.check(
                installed,
                List.of(new ModUpdateRequirementsChecker.StagedUpdate("b", "Mod B", "b-0.jar", "1.0", needsNested)),
                RUNTIME,
                Map.of());
        assertTrue(resNested.ok(), resNested.problems().toString());
    }

    private static String toml(String modId, String displayName, String version, String extraDeps) {
        return """
                modLoader="javafml"
                loaderVersion="[4,)"
                [[mods]]
                modId="%s"
                version="%s"
                displayName="%s"
                %s
                """.formatted(modId, version, displayName, extraDeps.replace("[[dependencies.placeholder]]", "[[dependencies." + modId + "]]"));
    }

    private static String dep(String target, String type, String range) {
        return dep(target, type, range, null);
    }

    private static String dep(String target, String type, String range, String side) {
        StringBuilder sb = new StringBuilder();
        sb.append("[[dependencies.placeholder]]\n");
        sb.append("modId=\"").append(target).append("\"\n");
        if (type != null) {
            sb.append("type=\"").append(type).append("\"\n");
        }
        if (range != null) {
            sb.append("versionRange=\"").append(range).append("\"\n");
        }
        if (side != null) {
            sb.append("side=\"").append(side).append("\"\n");
        }
        return sb.toString();
    }

    private static Path writeJar(Path path, String toml) throws IOException {
        Files.write(path, jarBytes(toml));
        return path;
    }

    private static byte[] jarBytes(String toml) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(toml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }
}
