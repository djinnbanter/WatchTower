package dev.mcstatus.watchtower.core.collect;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ModJarSideScannerTest {

    @Test
    void countsClientClasses(@TempDir Path temp) throws Exception {
        Path jar = temp.resolve("scanme.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new ZipEntry("net/minecraft/client/Minecraft.class"));
            zos.write(new byte[] { 1, 2, 3 });
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("com/example/MyMod.class"));
            zos.write(new byte[] { 1, 2 });
            zos.closeEntry();
        }
        ModJarSideScanner.ScanResult result = ModJarSideScanner.scan(jar);
        assertEquals(1, result.clientClasses());
        assertEquals(2, result.totalClasses());
        assertEquals(0.5, result.clientRatio(), 0.01);
    }

    private static Path jarWith(Path dir, String name, String... entries) throws Exception {
        Path jar = dir.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (String e : entries) {
                zos.putNextEntry(new ZipEntry(e));
                zos.write("{}".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return jar;
    }

    @Test
    void blockstateOrBlockModelOrItemModelOrBlockLootCountsAsContent(@TempDir Path temp) throws Exception {
        for (String entry : new String[] {
                "assets/decor/blockstates/chair.json",
                "assets/decor/models/block/chair.json",
                "assets/decor/models/item/chair.json",
                "data/decor/loot_table/blocks/chair.json",
                "data/decor/loot_tables/blocks/chair.json" }) {
            Path jar = jarWith(temp, Integer.toHexString(entry.hashCode()) + ".jar", entry);
            assertTrue(ModJarSideScanner.registersContent(jar), entry);
        }
    }

    @Test
    void jarWithoutContentResourcesIsNotContent(@TempDir Path temp) throws Exception {
        Path jar = jarWith(temp, "ui.jar", "META-INF/neoforge.mods.toml", "com/example/Ui.class",
                "assets/ui/lang/en_us.json", "assets/ui/textures/gui/panel.png", "assets/ui/models/gui/panel.json");
        assertFalse(ModJarSideScanner.registersContent(jar));
    }

    @Test
    void brokenOrMissingJarGivesNoSignalAndNoThrow(@TempDir Path temp) throws Exception {
        Path junk = temp.resolve("junk.jar");
        Files.write(junk, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
        assertFalse(ModJarSideScanner.registersContent(junk));
        assertFalse(ModJarSideScanner.registersContent(temp.resolve("nope.jar")));
        assertFalse(ModJarSideScanner.registersContent(null));
    }

    @Test
    void contentEntryPastTheEntryLimitIsNotLookedFor(@TempDir Path temp) throws Exception {
        String[] names = new String[ModJarSideScanner.MAX_CONTENT_ENTRIES + 1];
        for (int i = 0; i < ModJarSideScanner.MAX_CONTENT_ENTRIES; i++) {
            names[i] = "com/example/C" + i + ".class";
        }
        names[ModJarSideScanner.MAX_CONTENT_ENTRIES] = "assets/decor/blockstates/late.json";
        assertFalse(ModJarSideScanner.registersContent(jarWith(temp, "big.jar", names)));
    }
}
