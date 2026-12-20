package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReaderTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ModIconServiceTest {

    private static ModJarMetadataReader.ModEntry entry(String id, String jarFile, String logoPath) {
        ModJarMetadataReader.ModLogo logo = logoPath == null ? null : new ModJarMetadataReader.ModLogo(logoPath, 64, 64);
        return new ModJarMetadataReader.ModEntry(id, "1.0", id, null, null, null, List.of(),
                jarFile, false, null, List.of(), List.of(), logo);
    }

    private static void jar(Path path, String name, byte[] data) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            zos.putNextEntry(new ZipEntry(name));
            zos.write(data);
            zos.closeEntry();
        }
    }

    @Test
    void servesPngBytesWithEtag(@TempDir Path server) throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        byte[] png = ModJarMetadataReaderTest.png(64, 64);
        jar(mods.resolve("create.jar"), "logo.png", png);
        var icon = new ModIconService().load(mods, List.of(entry("create", "create.jar", "logo.png")), "create");
        assertTrue(icon.isPresent());
        assertArrayEquals(png, icon.get().bytes());
        assertTrue(icon.get().etag().startsWith("\""));
    }

    @Test
    void unknownIdOrNoLogoIsEmpty(@TempDir Path server) throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        jar(mods.resolve("a.jar"), "logo.png", ModJarMetadataReaderTest.png(64, 64));
        var service = new ModIconService();
        assertTrue(service.load(mods, List.of(entry("a", "a.jar", null)), "a").isEmpty());
        assertTrue(service.load(mods, List.of(entry("a", "a.jar", "logo.png")), "b").isEmpty());
    }

    @Test
    void rejectsOversizedAndNonPng(@TempDir Path server) throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        byte[] big = Arrays.copyOf(ModJarMetadataReaderTest.png(64, 64), ModIconService.MAX_BYTES + 10);
        jar(mods.resolve("big.jar"), "logo.png", big);
        jar(mods.resolve("fake.jar"), "logo.png", new byte[] {1, 2, 3});
        var service = new ModIconService();
        assertTrue(service.load(mods, List.of(entry("big", "big.jar", "logo.png")), "big").isEmpty());
        assertTrue(service.load(mods, List.of(entry("fake", "fake.jar", "logo.png")), "fake").isEmpty());
    }

    @Test
    void rejectsJarOutsideModsFolder(@TempDir Path server) throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        jar(server.resolve("evil.jar"), "logo.png", ModJarMetadataReaderTest.png(64, 64));
        var icon = new ModIconService().load(mods, List.of(entry("evil", "../evil.jar", "logo.png")), "evil");
        assertTrue(icon.isEmpty());
    }

    @Test
    void secondLoadComesFromCache(@TempDir Path server) throws IOException {
        Path mods = Files.createDirectories(server.resolve("mods"));
        jar(mods.resolve("create.jar"), "logo.png", ModJarMetadataReaderTest.png(64, 64));
        var service = new ModIconService();
        var entries = List.of(entry("create", "create.jar", "logo.png"));
        var first = service.load(mods, entries, "create");
        var second = service.load(mods, entries, "create");
        assertSame(first.get(), second.get());
    }
}
