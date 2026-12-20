package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Modrinth project ids resolve from the live ops-cache ({@code modrinth_scan.mods} / {@code updates}), never reports. */
class ModMutateProjectIdFactsTest {

    @Test
    void resolvesFromLiveModrinthScanModsAndUpdates(@TempDir Path server) throws Exception {
        Path opsFile = WatchtowerFiles.opsCache(server);
        Files.createDirectories(opsFile.getParent());
        Files.writeString(opsFile, """
                {
                  "modrinth_scan": {
                    "mods": [
                      {"id": "Railways", "modrinth_project_id": "proj_railways"},
                      {"id": "no_id"}
                    ],
                    "updates": [
                      {"mod_id": "Flywheel", "project_id": "proj_flywheel"}
                    ]
                  },
                  "optional": {
                    "mods": [
                      {"id": "legacy_only", "modrinth_project_id": "proj_legacy"}
                    ],
                    "modrinth_updates": [
                      {"mod_id": "legacy_upd", "project_id": "proj_legacy_upd"}
                    ]
                  }
                }
                """, StandardCharsets.UTF_8);

        assertEquals("proj_railways", ModMutateRunner.resolveProjectId(server, "railways"));
        assertEquals("proj_flywheel", ModMutateRunner.resolveProjectId(server, "flywheel"));
        assertNull(ModMutateRunner.resolveProjectId(server, "no_id"));
        assertNull(ModMutateRunner.resolveProjectId(server, "missing"));
        assertNull(ModMutateRunner.resolveProjectId(server, "legacy_only"));
        assertNull(ModMutateRunner.resolveProjectId(server, "legacy_upd"));
    }

    @Test
    void missingOpsCacheReturnsNull(@TempDir Path server) {
        assertNull(ModMutateRunner.resolveProjectId(server, "railways"));
        assertNull(ModMutateRunner.resolveProjectId(server, ""));
        assertNull(ModMutateRunner.resolveProjectId(null, "railways"));
    }
}
