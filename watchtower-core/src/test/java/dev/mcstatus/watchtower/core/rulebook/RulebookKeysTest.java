package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookKeysTest {

    @TempDir
    Path dir;

    @Test
    void pathsStayUnderWatchtower() {
        Path base = dir.resolve("watchtower").resolve("rulebook").normalize();
        for (Path p : List.of(
                WatchtowerFiles.rulebookDir(dir),
                WatchtowerFiles.rulebookCurrent(dir),
                WatchtowerFiles.rulebookPrevious(dir),
                WatchtowerFiles.rulebookImport(dir),
                WatchtowerFiles.rulebookIncoming(dir),
                WatchtowerFiles.rulebookStatus(dir))) {
            assertTrue(p.startsWith(base), p + " is not under " + base);
        }
        assertEquals(base, WatchtowerFiles.rulebookDir(dir));
        assertTrue(WatchtowerFiles.rulebookCurrent(dir).endsWith(Path.of("rulebook", "current")));
    }

    @Test
    void pathsMatchSources() throws Exception {
        Path file = WatchtowerFiles.rulebookCurrent(dir).resolve("rulebook.json.gz");
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[] {1});
        assertEquals(file, RulebookSources.officialCopy(dir));
    }

    @Test
    void unparseableKeysAreSkipped() {
        assertTrue(RulebookKeys.parse("replace-before-publish", "replace-before-publish").isEmpty());
    }

    @Test
    void oneGoodKeyIsKept() {
        List<byte[]> keys = RulebookKeys.parse("ab".repeat(32) + "\n", "not a key");
        assertEquals(1, keys.size());
        assertEquals(32, keys.get(0).length);
    }

    @Test
    void shippedKeysParse() {
        List<byte[]> keys = RulebookKeys.fromClasspath();
        assertEquals(2, keys.size());
        assertEquals(32, keys.get(0).length);
        assertEquals(32, keys.get(1).length);
    }
}
