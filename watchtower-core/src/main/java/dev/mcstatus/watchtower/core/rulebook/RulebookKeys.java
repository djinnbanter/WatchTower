package dev.mcstatus.watchtower.core.rulebook;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** The public keys that may sign a rulebook: the current key and a backup, both shipped in the jar. */
public final class RulebookKeys {

    static final String CURRENT_RESOURCE = "/rulebook/keys/current.hex";
    static final String BACKUP_RESOURCE = "/rulebook/keys/backup.hex";

    private RulebookKeys() {}

    /** The keys in the jar. A placeholder or unreadable file gives no key, so nothing verifies. */
    public static List<byte[]> fromClasspath() {
        return parse(read(CURRENT_RESOURCE), read(BACKUP_RESOURCE));
    }

    /** Each argument is one line of 64 lower-case hex characters. Anything else is skipped. */
    public static List<byte[]> parse(String currentHex, String backupHex) {
        List<byte[]> keys = new ArrayList<>();
        for (String line : new String[] {currentHex, backupHex}) {
            byte[] key = one(line);
            if (key != null) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static byte[] one(String line) {
        if (line == null) {
            return null;
        }
        String t = line.strip();
        if (t.length() != 64) {
            return null;
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return null;
            }
        }
        return HexFormat.of().parseHex(t);
    }

    private static String read(String resource) {
        try (InputStream in = RulebookKeys.class.getResourceAsStream(resource)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }
}
