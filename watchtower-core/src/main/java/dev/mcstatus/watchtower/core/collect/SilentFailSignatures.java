package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/**
 * Known silent-fail log signatures (KubeJS, CraftTweaker, datapack JSON, /reload).
 * The path is read from the first line only. A shape with a {@code next=} pattern also reads the lines that follow in
 * the same log record ({@link #matchNext}), because the game prints the exception below its message.
 *
 * <p>The line shapes are the rulebook list {@code list.log.silent_fails}, read through {@link LogDetectionLists}.
 * The title and the fix steps of a kind are the text of its rule, {@code issue.script.<kind>}; this class holds no
 * wording and no pattern.
 */
public final class SilentFailSignatures {

    public record Hit(
            String kind,
            String severity,
            String title,
            String path,
            Integer line,
            String sampleLine
    ) {
    }

    private SilentFailSignatures() {
    }

    /**
     * Match the first signature against {@code line}. Returns null when blank or no match.
     */
    public static Hit match(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        for (LogDetectionLists.SilentFail sig : LogDetectionLists.silentFails()) {
            Matcher m = sig.trigger().matcher(line);
            if (!m.find() || (sig.next() != null && !sig.next().matcher(line).region(m.end(), line.length()).find())) {
                continue;
            }
            return hit(sig, m, line);
        }
        return null;
    }

    /**
     * The hit a later line of the same record gives the message line {@code first}, or null. Only shapes that come
     * before the one {@code first} matched on its own can answer.
     */
    public static Hit matchNext(String first, String later) {
        if (first == null || later == null) {
            return null;
        }
        for (LogDetectionLists.SilentFail sig : LogDetectionLists.silentFails()) {
            Matcher m = sig.trigger().matcher(first);
            if (!m.find()) {
                continue;
            }
            if (sig.next() == null) {
                return null;
            }
            if (sig.next().matcher(later).find()) {
                return hit(sig, m, first);
            }
        }
        return null;
    }

    private static Hit hit(LogDetectionLists.SilentFail sig, Matcher m, String line) {
        String path = null;
        Integer lineNum = null;
        if (sig.pathGroup() > 0) {
            try {
                String g = m.group(sig.pathGroup());
                if (g != null && !g.isBlank()) {
                    path = g.strip().replaceFirst("_scripts:", "_scripts/");
                }
            } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) {
                // optional capture
            }
        }
        if (sig.lineGroup() > 0) {
            try {
                String g = m.group(sig.lineGroup());
                if (g != null && !g.isBlank()) {
                    lineNum = Integer.parseInt(g);
                }
            } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) {
                // optional capture
            }
        }
        String sample = line.length() > 240 ? line.substring(0, 240) : line;
        Rule rule = ruleFor(sig.kind());
        return new Hit(sig.kind(), sig.severity(), rule == null ? "" : rule.title(), path, lineNum, sample);
    }

    /** Fix steps for a known kind, read from the text of its rule, or an empty list. */
    public static List<String> fixStepsFor(String kind) {
        if (kind == null || kind.isBlank()) {
            return List.of();
        }
        Rule rule = ruleFor(kind);
        if (rule == null || !(rule.textSpec().get("fix_steps") instanceof List<?> steps)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object s : steps) {
            out.add(String.valueOf(s));
        }
        return List.copyOf(out);
    }

    private static final java.util.regex.Pattern LOG_HEADER = java.util.regex.Pattern.compile(
            "^(?:\\[[^\\]]{1,80}\\]\\s*)+:?\\s*");
    private static final java.util.regex.Pattern NUMBER = java.util.regex.Pattern.compile("\\d+");

    /**
     * A stable token for a row with no file path: the sample line without its log header (time, thread, logger),
     * every number as #, spaces folded, lower case. The same message at another time or with another count gives the
     * same token, so a line repeated on each reload or restart stays one row (LL5 Patch 7).
     */
    public static String dedupeToken(String sampleLine) {
        if (sampleLine == null) {
            return "";
        }
        String s = LOG_HEADER.matcher(sampleLine.strip()).replaceFirst("");
        s = NUMBER.matcher(s).replaceAll("#");
        return s.replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    /** The {@code issue.script.<kind>} rule of the live book, or of the built-in book when the live one has none. */
    private static Rule ruleFor(String kind) {
        String id = "issue.script." + kind.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        Rule found = find(RulebookHolder.current().current(), id);
        return found != null ? found : find(RulebookService.builtinBook(), id);
    }

    private static Rule find(Rulebook book, String id) {
        for (Rule r : book.rules()) {
            if (id.equals(r.id())) {
                return r;
            }
        }
        return null;
    }
}
