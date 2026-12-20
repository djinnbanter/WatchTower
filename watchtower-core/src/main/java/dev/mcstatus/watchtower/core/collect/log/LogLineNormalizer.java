package dev.mcstatus.watchtower.core.collect.log;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure line normalization shared by LogFatalCrash and CrashReportParser.
 * Handles Bootstrap:realStdoutPrintln wrappers, scoped Discord/markdown > quotes,
 * panel [Error]/[Fatal] tags, abbreviated Log4j loggers, and server-vs-client thread checks.
 */
public final class LogLineNormalizer {

    private static final Pattern STDOUT_PREFIX = Pattern.compile(
            "^(?:\\[[^\\]]+\\]\\s*)?\\[[^\\]]+/(?:INFO|WARN|ERROR|FATAL)\\]\\s*\\[[^\\]]+\\]:\\s*(?:\\[[\\w.$]*Bootstrap:realStdoutPrintln:\\d+\\]:|Bootstrap:realStdoutPrintln)\\s*");
    /** A panel level tag, after an optional bare HH:mm:ss time as some host panels print it ("13:15:19  [Error] ..."). */
    private static final Pattern PANEL_LEVEL = Pattern.compile(
            "^(?:\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d{1,3})?\\s+)?\\[(Error|Fatal)\\](?=\\s)");
    private static final Pattern SINGLE_QUOTE = Pattern.compile("^> (?!>)");
    private static final Pattern SERVER_THREAD = Pattern.compile(
            "\\[(?:Server thread|Server Watchdog|main|Worker-Main-[^\\]/]+)/(?:INFO|WARN|ERROR|FATAL)\\]|^\\[\\d{2}:\\d{2}:\\d{2} (?:ERROR|FATAL)\\]");
    private static final Pattern CLIENT_THREAD = Pattern.compile("\\[(?:Render thread|Client thread)/");

    private LogLineNormalizer() {
    }

    /**
     * Unwraps leading Discord/markdown single-level quote prefixes when at least 25% of the
     * first 40 lines carry a single {@code > } prefix, leaving RegistryDataLoader {@code >}/{@code >>}
     * indentation trees intact.
     */
    public static List<String> unwrapWrapperPrefixes(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        int quoted = 0;
        int checked = Math.min(lines.size(), 40);
        for (int i = 0; i < checked; i++) {
            String line = lines.get(i);
            if (line != null && SINGLE_QUOTE.matcher(line).find()) {
                quoted++;
            }
        }
        // >= 25% gate protects RegistryDataLoader trees
        boolean stripQuotes = checked > 0 && (quoted * 4) >= checked;
        List<String> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            String next = line == null ? "" : line;
            if (stripQuotes) {
                next = SINGLE_QUOTE.matcher(next).replaceFirst("");
            }
            out.add(next);
        }
        return out;
    }

    /**
     * Strips ModLauncher {@code Bootstrap:realStdoutPrintln} wrappers and optionally normalizes
     * host panel {@code [Error]} / {@code [Fatal]} prefixes into standard Log4j headers.
     */
    public static String normalizeLogLine(String line, boolean allowPanelLevels) {
        if (line == null) {
            return "";
        }
        String next = STDOUT_PREFIX.matcher(line).replaceFirst("");
        if (allowPanelLevels) {
            Matcher pm = PANEL_LEVEL.matcher(next);
            if (pm.find()) {
                String lvl = "Fatal".equalsIgnoreCase(pm.group(1)) ? "FATAL" : "ERROR";
                next = "[00:00:00] [Server thread/" + lvl + "] [panel/Panel]:" + next.substring(pm.end());
            }
        }
        return next;
    }

    /**
     * Returns true when the line carries a dedicated-server thread or thread-less timestamped
     * ERROR/FATAL header, while rejecting client/render threads.
     */
    public static boolean isServerFatalThread(String line) {
        if (line == null || CLIENT_THREAD.matcher(line).find()) {
            return false;
        }
        return SERVER_THREAD.matcher(line).find();
    }
}
