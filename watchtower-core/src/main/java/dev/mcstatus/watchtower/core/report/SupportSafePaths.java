package dev.mcstatus.watchtower.core.report;

import java.nio.file.Path;

/**
 * Path containment helpers for support pack file selection.
 */
public final class SupportSafePaths {

    private SupportSafePaths() {
    }

    /**
     * True when a client-supplied name is one plain file name: no separator, drive prefix or stream colon,
     * no Windows-illegal character, no control character or NUL, no "..", no leading or trailing dot or space,
     * and not a Windows reserved device name (CON, PRN, AUX, NUL, COM1-9, LPT1-9, with any extension).
     * Spaces, parentheses and "+" inside the name are fine.
     */
    public static boolean isSafeBasename(String name) {
        if (name == null || name.isBlank() || name.contains("..")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || ":/\\*?\"<>|".indexOf(c) >= 0) {
                return false;
            }
        }
        char first = name.charAt(0);
        char last = name.charAt(name.length() - 1);
        if (first == '.' || first == ' ' || last == '.' || last == ' ') {
            return false;
        }
        int dot = name.indexOf('.');
        String base = (dot < 0 ? name : name.substring(0, dot)).stripTrailing().toUpperCase(java.util.Locale.ROOT);
        if (base.equals("CON") || base.equals("PRN") || base.equals("AUX") || base.equals("NUL")) {
            return false;
        }
        if (base.length() == 4 && (base.startsWith("COM") || base.startsWith("LPT"))
                && base.charAt(3) >= '1' && base.charAt(3) <= '9') {
            return false;
        }
        return true;
    }

    public static Path resolveUnder(Path root, String relative) {
        if (root == null || relative == null || relative.isBlank()) {
            return null;
        }
        String rel = relative.replace('\\', '/');
        if (rel.startsWith("/") || rel.contains("..")) {
            return null;
        }
        Path resolved = root.toAbsolutePath().normalize().resolve(rel).normalize();
        if (!resolved.startsWith(root.toAbsolutePath().normalize())) {
            return null;
        }
        return resolved;
    }

    /** The file {@code basename} inside {@code dir}, or null when the name is not plain or would leave the folder. */
    public static Path resolveBasename(Path dir, String basename) {
        if (dir == null || !isSafeBasename(basename)) {
            return null;
        }
        try {
            Path root = dir.toAbsolutePath().normalize();
            Path resolved = root.resolve(basename).normalize();
            return resolved.startsWith(root) ? resolved : null;
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
    }
}
