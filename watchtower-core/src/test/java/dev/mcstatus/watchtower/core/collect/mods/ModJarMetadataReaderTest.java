package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

public class ModJarMetadataReaderTest {

    @Test
    void readsTomlFromJar(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("testmod-1.0.0.jar");
        writeJar(jar, """
                [[mods]]
                modId="testmod"
                version="1.0.0"
                displayName="Test Mod"
                description="Minimap for client"
                """);
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size());
        assertEquals("testmod", entries.get(0).id());
        assertEquals("Test Mod", entries.get(0).displayName());
    }

    @Test
    void listModsFromDirUsesToml(@TempDir Path server) throws IOException {
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        writeJar(mods.resolve("appleskin-3.0.9.jar"), """
                [[mods]]
                modId="appleskin"
                version="3.0.9"
                displayName="AppleSkin"
                """);
        JsonArray arr = ModJarMetadataReader.listModsFromDir(server.toString());
        assertEquals(1, arr.size());
        JsonObject mod = arr.get(0).getAsJsonObject();
        assertEquals("appleskin", mod.get("id").getAsString());
        assertEquals("AppleSkin", mod.get("display_name").getAsString());
    }

    @Test
    void parseTomlModsExtractsDependencies(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("mymod-1.0.jar");
        writeJar(jar, """
                [[mods]]
                modId="mymod"
                version="1.0"
                [[dependencies.mymod]]
                modId="neoforge"
                type="required"
                mandatory=true
                versionRange="[21.0,)"
                """);
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size());
        assertFalse(entries.get(0).dependencies().isEmpty());
        var dep = entries.get(0).dependencies().get(0);
        assertEquals("neoforge", dep.modId());
        assertEquals("[21.0,)", dep.versionRange());
        JsonObject json = ModJarMetadataReader.toJson(entries.get(0));
        assertEquals("[21.0,)", json.getAsJsonArray("dependencies").get(0).getAsJsonObject()
                .get("versionRange").getAsString());
    }

    @Test
    void detectsMcreatorAndJarFile(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("mymod-1.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write("""
                    [[mods]]
                    modId="mymod"
                    version="1.0"
                    """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("net/mcreator/mymod/Foo.class"));
            zos.write(new byte[] {1, 2, 3});
            zos.closeEntry();
        }
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).mcreator());
        assertEquals("mymod-1.0.jar", entries.get(0).jarFile());
        JsonObject json = ModJarMetadataReader.toJson(entries.get(0));
        assertTrue(json.get("is_mcreator").getAsBoolean());
        assertEquals("mymod-1.0.jar", json.get("jar_file").getAsString());
    }

    @Test
    void detectsFabricInNeoForgeJar(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("fabriconly-1.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("fabric.mod.json"));
            zos.write("{\"id\":\"fabriconly\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size());
        assertEquals("fabric_in_neoforge_jar", entries.get(0).loaderHint());
        assertEquals("fabric_in_neoforge_jar",
                ModJarMetadataReader.toJson(entries.get(0)).get("loader_hint").getAsString());
    }

    private static Path zipWith(Path jar, String entry, String text) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry(entry));
            zos.write(text.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return jar;
    }

    @Test
    void modIdsInReadsTheTomlIdsOnly(@TempDir Path dir) throws IOException {
        Path jar = zipWith(dir.resolve("foo-2.0.jar"), "META-INF/neoforge.mods.toml",
                "[[mods]]\nmodId=\"Bar\"\nversion=\"1\"\n[[mods]]\nmodId=\"baz\"\n");
        assertEquals(java.util.Set.of("bar", "baz"), ModJarMetadataReader.modIdsIn(jar));
    }

    @Test
    void modIdsInNeverGuessesFromTheFileName(@TempDir Path dir) throws IOException {
        Path noMeta = zipWith(dir.resolve("foo-2.0.jar"), "readme.txt", "hello");
        assertTrue(ModJarMetadataReader.modIdsIn(noMeta).isEmpty());
        Path notZip = Files.writeString(dir.resolve("foo-3.0.jar"), "not a jar");
        assertTrue(ModJarMetadataReader.modIdsIn(notZip).isEmpty());
        assertTrue(ModJarMetadataReader.modIdsIn(dir.resolve("missing.jar")).isEmpty());
    }

    @Test
    void modIdsInGivesAFabricJarsIdAndItsListedId(@TempDir Path dir) throws IOException {
        Path jar = zipWith(dir.resolve("fabriconly-1.0.jar"), "fabric.mod.json", "{\"id\":\"fabric_only\"}");
        java.util.Set<String> ids = ModJarMetadataReader.modIdsIn(jar);
        assertTrue(ids.contains("fabric_only"), ids.toString());
        assertTrue(ids.contains(ModJarMetadataReader.readJar(jar).get(0).id().toLowerCase(java.util.Locale.ROOT)),
                ids.toString());
    }

    @Test
    void detectsForgeInNeoForgeJar(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("forgeonly-1.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/mods.toml"));
            zos.write("[[mods]]\nmodId=\"forgeonly\"\nversion=\"1.0\"\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size());
        assertEquals("forge_in_neoforge_jar", entries.get(0).loaderHint());
        assertEquals("forge_in_neoforge_jar",
                ModJarMetadataReader.toJson(entries.get(0)).get("loader_hint").getAsString());
        // The TOML fallback still reads the names.
        assertEquals("forgeonly", entries.get(0).id());
    }

    @Test
    void jarWithBothTomlsHasNoHint(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("both-1.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (String name : new String[] {"META-INF/mods.toml", "META-INF/neoforge.mods.toml"}) {
                zos.putNextEntry(new ZipEntry(name));
                zos.write("[[mods]]\nmodId=\"both\"\nversion=\"1.0\"\n".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        assertNull(ModJarMetadataReader.readJar(jar).get(0).loaderHint());
    }

    // NEW behaviour (RFC E7): META-INF/mods.toml no longer counts as NeoForge metadata, so a Fabric jar that only has
    // mods.toml next to fabric.mod.json now gets the Fabric hint.
    @Test
    void fabricAndForgeTomlNowGetsFabricHint_NEW_BEHAVIOUR(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("fabricforge-1.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("fabric.mod.json"));
            zos.write("{\"id\":\"fabricforge\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("META-INF/mods.toml"));
            zos.write("[[mods]]\nmodId=\"fabricforge\"\nversion=\"1.0\"\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assertEquals("fabric_in_neoforge_jar", ModJarMetadataReader.readJar(jar).get(0).loaderHint());
    }

    @Test
    void normalNeoJarHasNoSpecialFlags(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("normal-1.0.jar");
        writeJar(jar, """
                [[mods]]
                modId="normal"
                version="1.0"
                """);
        var entries = ModJarMetadataReader.readJar(jar);
        assertFalse(entries.get(0).mcreator());
        assertNull(entries.get(0).loaderHint());
        assertEquals("normal-1.0.jar", entries.get(0).jarFile());
    }

    @Test
    void extractsMixinConfigsFromJar(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("create-6.0.0.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write("""
                    [[mods]]
                    modId="create"
                    version="6.0.0"
                    [[mixins]]
                    config="create.mixins.json"
                    """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("create.mixins.json"));
            zos.write("{\"required\":true}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("data/create/mixins_fake.json"));
            zos.write("{}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).mixinConfigs().contains("create.mixins.json"));
        assertFalse(entries.get(0).mixinConfigs().stream().anyMatch(p -> p.startsWith("data/")));
        JsonObject json = ModJarMetadataReader.toJson(entries.get(0));
        assertTrue(json.has("mixin_configs"));
        assertTrue(json.getAsJsonArray("mixin_configs").size() >= 1);
    }

    @Test
    void jarWithoutMixinsHasEmptyArray(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("plain-1.0.jar");
        writeJar(jar, """
                [[mods]]
                modId="plain"
                version="1.0"
                """);
        JsonObject json = ModJarMetadataReader.toJson(ModJarMetadataReader.readJar(jar).get(0));
        assertTrue(json.has("mixin_configs"));
        assertEquals(0, json.getAsJsonArray("mixin_configs").size());
    }

    @Test
    void parsesNestedJarInJarOntoParent(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("create-6.0.0.jar");
        byte[] innerToml = """
                [[mods]]
                modId="flywheel"
                version="1.0.2"
                displayName="Flywheel"
                """.getBytes(StandardCharsets.UTF_8);
        byte[] innerJarBytes;
        try (java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
             ZipOutputStream inner = new ZipOutputStream(bos)) {
            inner.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            inner.write(innerToml);
            inner.closeEntry();
            inner.finish();
            innerJarBytes = bos.toByteArray();
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write("""
                    [[mods]]
                    modId="create"
                    version="6.0.0"
                    displayName="Create"
                    """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("META-INF/jarjar/flywheel.jar"));
            zos.write(innerJarBytes);
            zos.closeEntry();
        }

        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals(1, entries.size(), "nested jar must not be a top-level ModEntry");
        assertEquals("create", entries.get(0).id());
        assertEquals(1, entries.get(0).jarInJar().size());
        var nested = entries.get(0).jarInJar().get(0);
        assertEquals("flywheel", nested.id());
        assertEquals("Flywheel", nested.displayName());
        assertEquals("META-INF/jarjar/flywheel.jar", nested.nestedPath());

        JsonObject json = ModJarMetadataReader.toJson(entries.get(0));
        assertTrue(json.has("jar_in_jar"));
        assertTrue(json.has("nested_mod_ids"));
        assertEquals("flywheel", json.getAsJsonArray("nested_mod_ids").get(0).getAsString());
        assertEquals("flywheel",
                json.getAsJsonArray("jar_in_jar").get(0).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void endOfLineCommentIsDroppedFromIdVersionAndName(@TempDir Path modsDir) throws IOException {
        Path jar = modsDir.resolve("aeronautics-1.0.jar");
        byte[] inner = """
                [[mods]]
                modId="veil" #mandatory
                version="1.2" # note
                displayName="A # B"
                """.getBytes(StandardCharsets.UTF_8);
        byte[] innerJarBytes;
        try (java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
             ZipOutputStream z = new ZipOutputStream(bos)) {
            z.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            z.write(inner);
            z.closeEntry();
            z.finish();
            innerJarBytes = bos.toByteArray();
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write("""
                    [[mods]]
                    modId="aeronautics" # top
                    version='1.0' # x
                    """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("META-INF/jarjar/veil.jar"));
            zos.write(innerJarBytes);
            zos.closeEntry();
        }
        var entries = ModJarMetadataReader.readJar(jar);
        assertEquals("aeronautics", entries.get(0).id());
        assertEquals("1.0", entries.get(0).version());
        var nested = entries.get(0).jarInJar().get(0);
        assertEquals("veil", nested.id());
        assertEquals("1.2", nested.version());
        assertEquals("A # B", nested.displayName());
    }

    @Test
    void listModsFromDirIncludesDisabledJar(@TempDir Path server) throws IOException {
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        writeJar(mods.resolve("appleskin-3.0.9.jar.disabled"), """
                [[mods]]
                modId="appleskin"
                version="3.0.9"
                displayName="AppleSkin"
                """);
        JsonArray arr = ModJarMetadataReader.listModsFromDir(server.toString());
        assertEquals(1, arr.size());
        JsonObject mod = arr.get(0).getAsJsonObject();
        assertEquals("appleskin", mod.get("id").getAsString());
        assertEquals("appleskin-3.0.9.jar.disabled", mod.get("jar_file").getAsString());
        assertTrue(mod.get("disabled").getAsBoolean());
    }

    @Test
    void listModsFromDirEnabledHasDisabledFalse(@TempDir Path server) throws IOException {
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        writeJar(mods.resolve("appleskin-3.0.9.jar"), """
                [[mods]]
                modId="appleskin"
                version="3.0.9"
                displayName="AppleSkin"
                """);
        JsonObject mod = ModJarMetadataReader.listModsFromDir(server.toString()).get(0).getAsJsonObject();
        assertFalse(mod.get("disabled").getAsBoolean());
    }

    @Test
    void readsSquareLogoFromModBlock(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("create-6.0.0.jar");
        writeJarWith(jar, """
                [[mods]]
                modId="create"
                version="6.0.0"
                logoFile="logo.png"
                """, Map.of("logo.png", png(128, 128)));
        var entry = ModJarMetadataReader.readJar(jar).get(0);
        assertNotNull(entry.logo());
        assertEquals("logo.png", entry.logo().path());
        assertEquals(128, entry.logo().width());
        assertEquals(128, entry.logo().height());
        assertTrue(entry.logo().square());
        JsonObject json = ModJarMetadataReader.toJson(entry);
        assertEquals("logo.png", json.get("logo_path").getAsString());
        assertEquals(128, json.get("logo_w").getAsInt());
        assertEquals(128, json.get("logo_h").getAsInt());
    }

    @Test
    void fallsBackToTopLevelLogoAndNormalisesPath(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("banner-1.0.jar");
        writeJarWith(jar, """
                modLoader="javafml"
                logoFile="/assets/banner/banner.png"
                [[mods]]
                modId="banner"
                version="1.0"
                """, Map.of("assets/banner/banner.png", png(400, 100)));
        var logo = ModJarMetadataReader.readJar(jar).get(0).logo();
        assertNotNull(logo);
        assertEquals("assets/banner/banner.png", logo.path());
        assertFalse(logo.square());
    }

    @Test
    void ignoresMissingNonPngAndFakePngLogos(@TempDir Path dir) throws IOException {
        Path missing = dir.resolve("a-1.0.jar");
        writeJarWith(missing, "[[mods]]\nmodId=\"a\"\nlogoFile=\"nope.png\"\n", Map.of());
        Path jpg = dir.resolve("b-1.0.jar");
        writeJarWith(jpg, "[[mods]]\nmodId=\"b\"\nlogoFile=\"logo.jpg\"\n", Map.of("logo.jpg", new byte[] {1, 2, 3}));
        Path fake = dir.resolve("c-1.0.jar");
        writeJarWith(fake, "[[mods]]\nmodId=\"c\"\nlogoFile=\"logo.png\"\n", Map.of("logo.png", new byte[] {1, 2, 3}));
        assertNull(ModJarMetadataReader.readJar(missing).get(0).logo());
        assertNull(ModJarMetadataReader.readJar(jpg).get(0).logo());
        assertNull(ModJarMetadataReader.readJar(fake).get(0).logo());
        assertFalse(ModJarMetadataReader.toJson(ModJarMetadataReader.readJar(missing).get(0)).has("logo_path"));
    }

    @Test
    void enrichModArrayCopiesLogoFields(@TempDir Path server) throws IOException {
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        writeJarWith(mods.resolve("create-6.0.0.jar"), """
                [[mods]]
                modId="create"
                version="6.0.0"
                logoFile="logo.png"
                """, Map.of("logo.png", png(64, 64)));
        JsonArray arr = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("id", "create");
        arr.add(row);
        ModJarMetadataReader.enrichModArray(arr, server.toString());
        assertEquals("logo.png", row.get("logo_path").getAsString());
        assertEquals(64, row.get("logo_w").getAsInt());
    }

    @Test
    void resolvesFileJarVersionFromManifestAndFallsBackToFilename(@TempDir Path dir) throws IOException {
        Path withManifest = dir.resolve("supplementaries-1.21-4.1.7.jar");
        writeJarWith(withManifest, """
                [[mods]]
                modId="supplementaries"
                version="${file.jarVersion}"
                displayName="Supplementaries"
                """, Map.of("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\nImplementation-Version: 1.21.1-4.1.7\n".getBytes(StandardCharsets.UTF_8)));
        assertEquals("1.21.1-4.1.7", ModJarMetadataReader.readJar(withManifest).get(0).version());

        Path noManifest = dir.resolve("supplementaries-1.21.1-4.1.7.jar");
        writeJar(noManifest, """
                [[mods]]
                modId="supplementaries"
                version="${file.jarVersion}"
                displayName="Supplementaries"
                """);
        assertEquals("1.21.1-4.1.7", ModJarMetadataReader.readJar(noManifest).get(0).version());
    }

    @Test
    void handlesQuotedDepOwnerAndDoesNotLeakFollowingSections(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("supplementaries-1.21.1-4.1.7.jar");
        writeJar(jar, """
                [[mods]]
                modId="supplementaries"
                version="1.21.1-4.1.7"
                [[dependencies."supplementaries"]]
                modId="moonlight"
                type="required"
                versionRange="[1.21.1-3.9.0,)"
                [[mixins]]
                config="supplementaries.mixins.json"
                [modproperties.supplementaries]
                modId="wrong"
                versionRange="[999,)"
                """);
        var entry = ModJarMetadataReader.readJar(jar).get(0);
        assertEquals(1, entry.dependencies().size(), entry.dependencies().toString());
        assertEquals("moonlight", entry.dependencies().get(0).modId());
        assertEquals("[1.21.1-3.9.0,)", entry.dependencies().get(0).versionRange());
    }

    @Test
    void preservesIncompatibleTypeAndMandatoryFalseWithoutType(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("mymod-1.0.jar");
        writeJar(jar, """
                [[mods]]
                modId="mymod"
                version="1.0"
                [[dependencies.mymod]]
                modId="badmod"
                type="incompatible"
                versionRange="[1.0,)"
                [[dependencies.mymod]]
                modId="optmod"
                mandatory=false
                versionRange="[1.0,)"
                """);
        var deps = ModJarMetadataReader.readJar(jar).get(0).dependencies();
        assertEquals(2, deps.size());
        assertEquals("incompatible", deps.get(0).type());
        assertFalse(deps.get(0).mandatory(), "incompatible must never be mandatory");
        assertEquals("optional", deps.get(1).type());
        assertFalse(deps.get(1).mandatory());
    }

    @Test
    void incompatibleAndDiscouragedAreNeverMandatoryEvenIfLegacyFlagSet(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("create-6.0.6.jar");
        writeJar(jar, """
                [[mods]]
                modId="create"
                version="6.0.6"
                [[dependencies.create]]
                modId="palladium"
                type="incompatible"
                versionRange="[0,)"
                [[dependencies.create]]
                modId="radium"
                type="incompatible"
                mandatory=true
                versionRange="[0,)"
                [[dependencies.create]]
                modId="optifine"
                type="discouraged"
                versionRange="[0,)"
                """);
        var deps = ModJarMetadataReader.readJar(jar).get(0).dependencies();
        assertEquals(3, deps.size());
        for (var dep : deps) {
            assertFalse(dep.mandatory(), dep.modId() + " (" + dep.type() + ") must not be mandatory");
        }
    }

    private static void writeJarWith(Path jar, String toml, Map<String, byte[]> extra) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(toml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            for (var e : extra.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    /** Minimal PNG: signature + IHDR (enough for the size reader). */
    public static byte[] png(int width, int height) {
        ByteBuffer b = ByteBuffer.allocate(33);
        b.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        b.putInt(13);
        b.put(new byte[] {'I', 'H', 'D', 'R'});
        b.putInt(width);
        b.putInt(height);
        b.put(new byte[] {8, 6, 0, 0, 0});
        b.putInt(0);
        return b.array();
    }

    private static void writeJar(Path jar, String toml) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(toml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }
}
