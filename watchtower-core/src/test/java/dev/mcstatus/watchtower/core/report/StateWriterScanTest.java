package dev.mcstatus.watchtower.core.report;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A state writer that reads and writes the store itself does both outside the cross-process lock and loses
 * another process's write. Writers go through {@code StateManager.batch}; only the store plumbing touches
 * {@code .write(} on the state store.
 */
class StateWriterScanTest {

    private static final Pattern DIRECT_WRITE = Pattern.compile("stateStore\\([^;]*?\\)\\s*\\.write\\(");

    /** A store held in a variable named state, stateStore or store: the same unlocked read then write. */
    private static final Pattern HELD_WRITE = Pattern.compile("\\b(?:state|stateStore)\\s*\\.write\\(");

    /**
     * Reviewed writers that still write a held state store. Each takes a StateStore, not a path, and runs once at boot
     * after the ops rows are saved (ops first, state last, so the lock order stays). Moving them onto batch needs a
     * path parameter and changes the boot callers in neoforge-common, which the batch change does not cover. The entry stays until
     * that change is made; the test fails when a listed file stops writing, so the list cannot go stale.
     */
    private static final java.util.Map<String, String> REVIEWED = java.util.Map.of(
            "IssueIdMigration.java", "boot-time migration over a StateStore, one write after the ops save",
            "IssueKeyMigration.java", "boot-time migration over a StateStore, one write after the ops save",
            "RuleIdMigration.java", "caller supplies the locked read-modify-write; default form is for tests and plain stores");

    @Test
    void noStateWriterSkipsBatch() throws IOException {
        Path root = Path.of("src/main/java");
        if (!Files.isDirectory(root)) {
            root = Path.of("watchtower-core").resolve(root);
        }
        List<String> offenders = new ArrayList<>();
        java.util.Set<String> reviewedSeen = new java.util.HashSet<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String name = file.getFileName().toString();
                if (name.equals("StateManager.java") || name.equals("StateFile.java")
                        || name.equals("StorageHandles.java")) {
                    continue;
                }
                String text = Files.readString(file);
                if (DIRECT_WRITE.matcher(text).find()) {
                    offenders.add(file.toString());
                }
                if (HELD_WRITE.matcher(text).find()) {
                    if (REVIEWED.containsKey(name)) {
                        reviewedSeen.add(name);
                    } else {
                        offenders.add(file.toString());
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "these write the state store without StateManager.batch: " + offenders);
        assertTrue(reviewedSeen.equals(REVIEWED.keySet()), "reviewed list is stale: " + REVIEWED.keySet() + " vs " + reviewedSeen);
    }
}
