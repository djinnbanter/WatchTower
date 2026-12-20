package dev.mcstatus.watchtower.core.config;

import java.util.Locale;

/**
 * The one reading of an on/off line in watchtower.conf. A missing or blank value takes the key's default.
 * {@code 1}, {@code true} and {@code yes} (any case) are on. Any other value is off.
 */
public final class ConfSwitch {

    private ConfSwitch() {}

    /** {@code raw} is the value as written, or null when the key is not in the file. Missing or blank uses the key default. */
    public static boolean on(String raw, ConfKey key) {
        return on(raw, Boolean.parseBoolean(key.defaultValue()));
    }

    /** Looks the key up by name. A name that is not a known key reads on when missing or blank. */
    public static boolean onNamed(String raw, String keyName) {
        return ConfKeys.find(keyName)
                .map(k -> on(raw, k))
                .orElseGet(() -> on(raw, true));
    }

    /** The same reading with the default used when the value is missing or blank. */
    public static boolean on(String raw, boolean whenMissing) {
        if (raw == null || raw.isBlank()) {
            return whenMissing;
        }
        String v = raw.toLowerCase(Locale.ROOT);
        return v.equals("1") || v.equals("true") || v.equals("yes");
    }
}
