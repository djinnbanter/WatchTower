package dev.mcstatus.watchtower.core.rulebook;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T9 fix round: every file under {@code rulebook/} and the fact catalogue must be strict UTF-8. A stray Latin-1
 * byte reads as U+FFFD and ships that way in {@code builtin.json.gz}.
 */
class RulebookFilesAreUtf8Test {

    private static Path root() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("watchtower-core")) ? here : here.getParent();
    }

    private static List<String> bad(Path file) throws IOException {
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(file)));
            return List.of();
        } catch (CharacterCodingException e) {
            return List.of(file + ": " + e);
        }
    }

    @Test
    void everyRulebookFileAndTheFactCatalogueDecodeAsStrictUtf8() throws IOException {
        Path root = root();
        Path facts = root.resolve("watchtower-core/src/main/resources/rulebook/facts.json");
        assertTrue(Files.isRegularFile(facts), "facts.json not found");
        List<String> problems = new ArrayList<>(bad(facts));
        int checked = 1;
        try (Stream<Path> walk = Files.walk(root.resolve("rulebook"))) {
            for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                problems.addAll(bad(p));
                checked++;
            }
        }
        assertTrue(checked > 100, "too few files checked: " + checked);
        assertEquals(List.of(), problems);
    }
}
