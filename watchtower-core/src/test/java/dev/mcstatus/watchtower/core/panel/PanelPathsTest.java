package dev.mcstatus.watchtower.core.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class PanelPathsTest {

    /** A server folder right under a drive or filesystem root: its parent has no file name. The CLI hit this from D:\mc-status. */
    @Test
    void serverFolderUnderTheRootIsNotAPanelVolume() {
        Path root = Path.of("").toAbsolutePath().getRoot();
        assertNull(PanelPaths.volumeRootFromServerDir(root.resolve("mc-server"), null));
    }

    @Test
    void serverFolderInsideVolumesGivesThePanelRoot() {
        Path panel = Path.of("").toAbsolutePath().getRoot().resolve("srv").resolve("pterodactyl");
        Path server = panel.resolve("volumes").resolve("abc-123");
        assertEquals(panel, PanelPaths.volumeRootFromServerDir(server, null));
    }
}
