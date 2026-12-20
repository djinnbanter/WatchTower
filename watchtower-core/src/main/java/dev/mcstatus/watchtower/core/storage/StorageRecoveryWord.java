package dev.mcstatus.watchtower.core.storage;

import java.util.Locale;

/**
 * Reads a STORAGE_RECOVERY value the way boot does: a word, then optionally {@code by <name>}.
 * The mod and the CLI both call this, so they cannot disagree about what a value means.
 */
public final class StorageRecoveryWord {

    private StorageRecoveryWord() {
    }

    /** {@code word} is lower case; {@code chosenBy} is the name after {@code by}, or null; {@code wellFormed} is false for any other trailing text. */
    public record Parsed(String word, String chosenBy, boolean wellFormed) {
    }

    public static Parsed parse(String raw) {
        String[] parts = raw.strip().split("\\s+", 2);
        String word = parts[0].toLowerCase(Locale.ROOT);
        String chosenBy = null;
        boolean wellFormed = true;
        if (parts.length == 2) {
            String rest = parts[1].strip();
            if (rest.regionMatches(true, 0, "by ", 0, 3) && !rest.substring(3).isBlank()) {
                chosenBy = rest.substring(3).strip();
            } else {
                wellFormed = false;
            }
        }
        return new Parsed(word, chosenBy, wellFormed);
    }
}
