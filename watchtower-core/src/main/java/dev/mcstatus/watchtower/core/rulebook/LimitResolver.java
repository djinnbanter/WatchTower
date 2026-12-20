package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one place that answers what a limit's number is and where it came from. Conf (a number in the
 * admin's watchtower.conf under the limit's conf key) beats the merged rulebook, whose entries are
 * already ordered official, built-in. Immutable and thread-safe: build a new one on every conf change.
 */
public final class LimitResolver {

    public enum LimitSource {
        CONF("conf"), OFFICIAL("official"), BUILTIN("built-in"), ABSENT("absent");

        private final String word;

        LimitSource(String word) {
            this.word = word;
        }

        /** The word the limits route and the Desk use: conf, official, built-in. */
        public String word() {
            return word;
        }
    }

    private static final String[][] BANDS = {
            {"tps", "TPS"}, {"mspt", "MSPT"}, {"heap_pct", "heap"}, {"cpu_pct", "CPU"},
            {"disk_pct", "disk"}, {"thermal_c", "thermal"}};

    private final Map<String, Double> values;
    private final Map<String, LimitSource> sources;
    private final Map<String, List<String>> lists;
    private final List<String> crossed;
    private final boolean confRead;

    public LimitResolver(Rulebook merged, WatchtowerConf conf) {
        this(merged, conf == null ? null : conf.present());
    }

    public LimitResolver(Rulebook merged, Map<String, String> confPresent) {
        this(merged, confPresent, confPresent != null);
    }

    private LimitResolver(Rulebook merged, Map<String, String> confPresent, boolean confRead) {
        this.confRead = confRead;
        Map<String, String> conf = confPresent == null ? Map.of() : confPresent;
        Map<String, Double> v = new LinkedHashMap<>();
        Map<String, LimitSource> s = new LinkedHashMap<>();
        for (Map.Entry<String, LimitDef> e : merged.limitDefs().entrySet()) {
            String name = e.getKey();
            LimitDef def = e.getValue();
            Double fromConf = confNumber(def, conf);
            if (fromConf == null && "limit.issue.max_rows".equals(name)) {
                fromConf = issueMaxRowsFromConf(conf);
            }
            if (fromConf != null) {
                v.put(name, fromConf);
                s.put(name, LimitSource.CONF);
            } else {
                v.put(name, def.value());
                s.put(name, fromBook(merged.limitSources().get(name)));
            }
        }
        values = Collections.unmodifiableMap(v);
        sources = Collections.unmodifiableMap(s);
        lists = merged.lists();
        crossed = findCrossed(merged.limitDefs());
    }

    /** Resolver that ignores conf. */
    public static LimitResolver bookOnly(Rulebook merged) {
        return new LimitResolver(merged, Map.of(), false);
    }

    /**
     * True when this resolver was built from the admin's conf (an empty conf counts). False for {@link #bookOnly}
     * and a null conf: an admin setting reads as the book default here, so a caller about to delete data on one
     * must not act on it.
     */
    public boolean confRead() {
        return confRead;
    }

    /**
     * A value that is equal for two resolvers with the same numbers, number sources and lists, and unequal
     * otherwise. A cache of a result built from this resolver keys on it; it keeps no reference to the book.
     */
    public Object cacheKey() {
        return java.util.List.of(values, sources, lists);
    }

    /** The limit's number, or NaN when the name is unknown. */
    public double value(String limitName) {
        Double d = values.get(limitName);
        return d == null ? Double.NaN : d;
    }

    public LimitSource source(String limitName) {
        LimitSource s = sources.get(limitName);
        return s == null ? LimitSource.ABSENT : s;
    }

    /** The list's items unchanged, or an empty list when the name is unknown. Unmodifiable. */
    public List<String> list(String listName) {
        List<String> l = lists.get(listName);
        return l == null ? List.of() : l;
    }

    /**
     * One plain sentence per band pair whose warn number sits at or past its danger number (for TPS,
     * at or below). Both numbers stay as written; the caller decides whether to log.
     */
    public List<String> crossedBands() {
        return crossed;
    }

    private static LimitSource fromBook(Source src) {
        if (src == Source.OFFICIAL) {
            return LimitSource.OFFICIAL;
        }
        return LimitSource.BUILTIN;
    }

    private static Double confNumber(LimitDef def, Map<String, String> conf) {
        if (def.conf() == null || def.conf().isBlank()) {
            return null;
        }
        String raw = conf.get(def.conf());
        if (raw == null || raw.isBlank()) {
            return null;
        }
        boolean isInt = dev.mcstatus.watchtower.core.config.ConfKeys.find(def.conf())
                .map(k -> k.type() == dev.mcstatus.watchtower.core.config.ConfKey.Type.INT).orElse(false);
        double d;
        try {
            d = isInt ? Integer.parseInt(raw.trim()) : Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            return null;
        }
        if (def.min() != null && d < def.min()) {
            d = def.min();
        }
        if (def.max() != null && d > def.max()) {
            d = def.max();
        }
        return d;
    }

    private static Double issueMaxRowsFromConf(Map<String, String> conf) {
        if (conf == null) {
            return null;
        }
        String raw = conf.get("ISSUE_MAX_ROWS");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int n = Integer.parseInt(raw.trim());
            return (double) Math.max(50, Math.min(5000, n));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private List<String> findCrossed(Map<String, LimitDef> defs) {
        List<String> out = new ArrayList<>();
        for (String[] b : BANDS) {
            String warnName = "limit.band." + b[0] + ".warn";
            String dangerName = "limit.band." + b[0] + ".danger";
            Double w = values.get(warnName);
            Double d = values.get(dangerName);
            if (w == null || d == null) {
                continue;
            }
            boolean inverted = b[0].equals("tps");
            if (inverted ? w <= d : w >= d) {
                String key = confOf(defs.get(warnName));
                String level = "warning";
                if (key == null) {
                    key = confOf(defs.get(dangerName));
                    level = "danger";
                }
                out.add("The " + b[1] + " warning level (" + num(w) + ") is not " + (inverted ? "above" : "below")
                        + " the danger level (" + num(d) + ")."
                        + (key == null ? "" : " " + key + " in watchtower.conf sets the " + level + " level.")
                        + " WatchTower keeps your numbers.");
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static String confOf(LimitDef def) {
        return def == null || def.conf() == null || def.conf().isBlank() ? null : def.conf();
    }

    private static String num(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d);
    }
}
