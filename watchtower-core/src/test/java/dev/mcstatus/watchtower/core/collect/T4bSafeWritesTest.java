package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.intel.IntelligencePackStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R50 T4b: the moved writers leave whole files and no temp leftovers, with the same bytes as before. */
class T4bSafeWritesTest {
    @TempDir
    Path temp;

    private static List<String> tmpNames(Path root) throws Exception {
        try (Stream<Path> s = Files.walk(root)) {
            return s.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".tmp") || n.endsWith(".watchtower-tmp")
                            || n.endsWith(".watchtower-restore-tmp"))
                    .toList();
        }
    }

    @Test
    void swapAndBackupLeaveNoTempFilesAndKeepJarBytes() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Path dl = staging.resolve("dl.jar");
        Files.write(dl, new byte[] {0, 1, 2, (byte) 0xff, 10});

        var r = ModJarSwap.applySwap(mods, backups, dl, "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "1.1", "mut_1", "acc", "owner", "foo-1.1.jar"));
        assertTrue(r.ok(), r.message());
        assertEquals(List.of(), tmpNames(mods));
        assertEquals(List.of(), tmpNames(backups));
        assertTrue(java.util.Arrays.equals(new byte[] {0, 1, 2, (byte) 0xff, 10},
                Files.readAllBytes(mods.resolve("foo-1.1.jar"))));

        var restored = new ModMutateBackupStore(backups).restore(mods, r.backupId());
        assertTrue(restored.ok(), restored.message());
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
        assertEquals(List.of(), tmpNames(mods));
    }

    @Test
    void disableAndEnableRenameWithoutTemps() throws Exception {
        Path mods = temp.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("a.jar"), "x");
        assertTrue(ModJarDisable.disable(mods, "a.jar").ok());
        assertTrue(Files.exists(mods.resolve("a.jar.disabled")));
        assertTrue(ModJarDisable.enable(mods, "a.jar.disabled").ok());
        assertEquals("x", Files.readString(mods.resolve("a.jar")));
        assertEquals(List.of(), tmpNames(mods));
    }

    @Test
    void markerAndIntelPackAreWholeFiles() throws Exception {
        Path marker = temp.resolve("watchtower").resolve("marker.json");
        JsonObject payload = new JsonObject();
        payload.addProperty("last_at", "2026-11-14T10:00:00Z");
        ExternalBackupDetector.writeMarker(marker, payload);
        assertEquals(new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(payload),
                Files.readString(marker));

        Path server = temp.resolve("server");
        Files.createDirectories(server);
        IntelligencePackStore.writeActive(server, "{\"a\":1}");
        assertFalse(tmpNames(temp).stream().anyMatch(n -> n.startsWith(".")));
        assertEquals(List.of(), tmpNames(temp));
    }
}
