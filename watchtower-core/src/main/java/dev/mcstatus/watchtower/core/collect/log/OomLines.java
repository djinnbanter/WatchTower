package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.regex.Pattern;

/**
 * Which log lines say that the JVM ran out of memory: the exception line of an error record, the JVM's own line, or an error
 * record of the game or the loader that says it. Chat, command output and quoted text never do. One reader per log. The DR
 * twin is oomLine.js.
 */
final class OomLines {

    private static final String WORD = "OutOfMemoryError";
    private static final int KEPT = 400;
    private static final Pattern THROWN = Pattern.compile("^\\s*(?:Caused by: |Suppressed: )?java\\.lang\\.OutOfMemoryError(?=:|\\s*$)");
    private static final Pattern THREAD = Pattern.compile(
            "^(?:Exception in thread \"[^\"]{0,200}\" |Terminating due to )java\\.lang\\.OutOfMemoryError(?=:|\\s*$)");
    private static final Pattern SAID = Pattern.compile("^[^\"'<>]{0,200}\\bjava\\.lang\\.OutOfMemoryError(?=:|\\s*$)");
    private static final Pattern HEAD = Pattern.compile("^(?:\\[[^\\]]{0,120}\\] ?){1,3}: ?");

    /** The last lines that may start a record, newest first. They are looked at only when an out of memory line comes. */
    private final ArrayDeque<String> heads = new ArrayDeque<>();

    /** True when the line, already cut to a line's length, says it. */
    boolean takes(String line) {
        boolean start = mayStart(line);
        if (line.contains(WORD) && says(line, start && LogKnownIssues.isRecordStart(line))) {
            keep(line, start);
            return true;
        }
        keep(line, start);
        return false;
    }

    private void keep(String line, boolean start) {
        if (start) {
            heads.addFirst(line);
            if (heads.size() > KEPT) {
                heads.removeLast();
            }
        }
    }

    private static boolean mayStart(String line) {
        return !line.isEmpty() && (line.charAt(0) == '[' || line.charAt(0) >= '0' && line.charAt(0) <= '9');
    }

    private boolean says(String line, boolean start) {
        String stream = LogKnownIssues.streamText(line);
        if (!start) {
            return THREAD.matcher(line).find()
                    || THROWN.matcher(stream != null ? stream : line).find() && !Boolean.FALSE.equals(inErrorRecord());
        }
        if (!errorRecord(line)) {
            return false;
        }
        String message = stream != null ? stream : HEAD.matcher(line).replaceFirst("");
        if (THROWN.matcher(message).find() || THREAD.matcher(message).find()) {
            return true;
        }
        String said = stream == null ? ModLogCause.gameMessage(line) : null;
        return said != null && SAID.matcher(said).find();
    }

    private static boolean errorRecord(String line) {
        return LogKnownIssues.streamText(line) != null || LogKnownIssues.isWarnRecord(line);
    }

    /** Whether the line stands in an error record, or null when no record start was seen: a pasted stack has none. */
    private Boolean inErrorRecord() {
        for (Iterator<String> it = heads.iterator(); it.hasNext(); ) {
            String head = it.next();
            if (LogKnownIssues.isRecordStart(head)) {
                return errorRecord(head);
            }
        }
        return null;
    }
}
