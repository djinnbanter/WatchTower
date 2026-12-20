package dev.mcstatus.watchtower.core.report;

/**
 * Always-on redaction for support bundle text artifacts.
 * Binary Spark profiles are listed by name only — never packed raw.
 *
 * <p>The rules live in {@link RedactionRules}; this class keeps the static entry points the code base already
 * calls and uses the same rule set, without player tokens.
 */
public final class SupportRedactor {

    private SupportRedactor() {
    }

    public static String redactText(String input) {
        return RedactionRules.standard().redactText(input, null, null);
    }

    public static String redactLine(String line) {
        return RedactionRules.standard().redactLine(line, null, null);
    }

    public static String redactConfOrToml(String input) {
        return redactText(input);
    }

    /** Redact IP-like strings and secret values inside JSON text without parsing structure. */
    public static String redactJsonText(String json) {
        return RedactionRules.standard().redactJsonText(json, null, null);
    }

    public static boolean looksLikeSecretKey(String key) {
        return RedactionRules.looksLikeSecretKey(key);
    }
}
