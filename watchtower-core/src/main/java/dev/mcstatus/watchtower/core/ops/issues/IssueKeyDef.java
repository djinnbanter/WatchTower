package dev.mcstatus.watchtower.core.ops.issues;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;

import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * One declared issue key. Keys are matched upper-cased, as the ledger does. The admin may touch any declared
 * key, so {@code admin} is never listed in {@link #writers()}.
 *
 * @param key            the exact key, the prefix, or a label for a pattern def
 * @param family         shared family name or null
 * @param exclusiveInFamily only one open row per family at a time
 * @param writers        who may raise it: live, report, rule, notice
 * @param window         live or report
 * @param inputBlock     ops-doc block that must be present for the key to count as evaluated, or null;
 *                       {@code a|b} means either block
 * @param detector       detector switch that can turn the key off, or null
 * @param rowTest        pattern defs only: picks the rows the def covers
 */
public record IssueKeyDef(String key, Match match, String family, boolean exclusiveInFamily, Set<String> writers,
                          String window, Resolve resolve, String inputBlock, String detector,
                          Predicate<IssuesLiveRecord> rowTest) {

    public enum Match { EXACT, PREFIX, PATTERN }

    public IssueKeyDef {
        writers = Set.copyOf(writers);
    }

    public boolean allows(String writer) {
        return IssueKeys.ADMIN.equals(writer) || writers.contains(writer);
    }

    /** True when the key (any case) is this def's exact key or starts with its prefix. Pattern defs never match a bare key. */
    public boolean matches(String rawKey) {
        if (rawKey == null) {
            return false;
        }
        String k = rawKey.trim().toUpperCase(Locale.ROOT);
        String d = key.toUpperCase(Locale.ROOT);
        return switch (match) {
            case EXACT -> k.equals(d);
            case PREFIX -> k.startsWith(d.endsWith("*") ? d.substring(0, d.length() - 1) : d);
            case PATTERN -> false;
        };
    }

    int prefixLength() {
        String d = key.endsWith("*") ? key.substring(0, key.length() - 1) : key;
        return d.length();
    }
}
