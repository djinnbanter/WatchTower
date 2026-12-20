package dev.mcstatus.watchtower.core.rulebook;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares mod and Minecraft version strings for rulebook conditions.
 * <p>
 * Rules are in {@code spikes/rulebook-format/versions/RESULTS.md}. {@link Result#INCOMPARABLE} means
 * "no match" in a rule; it never means older or newer. This method never throws.
 */
public final class VersionCompare {

    public enum Result { LESS, EQUAL, GREATER, INCOMPARABLE }

    private static final String MC = "(?:1\\.(?:[7-9]|1\\d|2[01])|26\\.\\d+)(?:\\.(?:\\d+|x))?";
    private static final String LOADER = "(?:neoforge|forge|fabric|quilt)";
    private static final Pattern MC_PREFIX = Pattern.compile(
            "^(?:mc)?(" + MC + ")[-_](?:" + LOADER + "[-_])?v?(?=\\d)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MC_SUFFIX = Pattern.compile(
            "[-_+](?:" + LOADER + "[-_+]?)?(?:mc)?(" + MC + ")(?:[-_+].*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MC_ANY = Pattern.compile(
            "(?:^|[-_+])(?:" + LOADER + "[-_+]?)?(?:mc)?(" + MC + ")(?=$|[-_+])", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRE_META = Pattern.compile(
            "^(alpha|beta|rc|pre)(?=\\d|[.\\-_]|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CORE = Pattern.compile("^\\d+(?:\\.\\d+)*");
    private static final Pattern SPLIT = Pattern.compile("[-._~]+|(?<=\\d)(?=[a-z])|(?<=[a-z])(?=\\d)");
    private static final Pattern STARTS_DIGIT = Pattern.compile("^\\d.*", Pattern.DOTALL);
    private static final Pattern STARTS_MC_DIGIT = Pattern.compile("^mc\\d.*", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern ENDS_CUT = Pattern.compile(".*[.\\-+]$", Pattern.DOTALL);
    private static final Pattern SINGLE_LETTER = Pattern.compile("^[a-z]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUALIFIER_START = Pattern.compile("^[-._~]?[a-z0-9].*", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    // A whole string that is itself a Minecraft version, used only to tell the 26.x era from the 1.x era.
    private static final Pattern BARE_NEW_MC = Pattern.compile("^26\\.\\d+(?:\\.\\d+)?$");
    private static final Pattern BARE_OLD_MC = Pattern.compile("^1\\.(?:1[2-9]|2[01])(?:\\.\\d+)?$");

    private static final Map<String, Integer> RANK = Map.ofEntries(
            Map.entry("snapshot", 0), Map.entry("dev", 0),
            Map.entry("alpha", 1), Map.entry("a", 1),
            Map.entry("beta", 2), Map.entry("b", 2),
            Map.entry("pre", 3), Map.entry("rc", 3), Map.entry("cr", 3),
            Map.entry("release", 4), Map.entry("final", 4), Map.entry("ga", 4),
            Map.entry("build", 5));
    private static final Set<String> IGNORE = Set.of("neoforge", "forge", "fabric", "quilt", "full", "lts", "mc");

    private static final int RANK_RELEASE = 4;
    private static final int RANK_LETTER = 6;
    private static final int RANK_UNKNOWN = -1;

    private record Parsed(String mc, boolean bareNewMc, boolean bareOldMc, List<Long> nums, int rank, List<Long> q) {}

    private VersionCompare() {}

    public static Result compare(String a, String b) {
        try {
            return compareInner(a, b);
        } catch (RuntimeException | StackOverflowError e) {
            return Result.INCOMPARABLE;
        }
    }

    private static Result compareInner(String a, String b) {
        if (a == null || b == null) {
            return Result.INCOMPARABLE;
        }
        Parsed pa = parse(a);
        Parsed pb = parse(b);
        if (pa == null || pb == null) {
            return Result.INCOMPARABLE;
        }
        if (pa.mc() != null && pb.mc() != null && !pa.mc().equalsIgnoreCase(pb.mc())) {
            return Result.INCOMPARABLE;
        }
        if ((pa.bareNewMc() && pb.bareOldMc()) || (pa.bareOldMc() && pb.bareNewMc())) {
            return Result.INCOMPARABLE;
        }
        int c = cmpList(pa.nums(), pb.nums());
        if (c != 0) {
            return of(c);
        }
        if (pa.rank() < 0 || pb.rank() < 0) {
            return Result.INCOMPARABLE;
        }
        if (pa.rank() != pb.rank()) {
            return pa.rank() < pb.rank() ? Result.LESS : Result.GREATER;
        }
        return of(cmpList(pa.q(), pb.q()));
    }

    private static Result of(int c) {
        return c < 0 ? Result.LESS : c > 0 ? Result.GREATER : Result.EQUAL;
    }

    private static Parsed parse(String raw) {
        String s = raw.trim();
        if (s.length() > 1 && (s.charAt(0) == 'v' || s.charAt(0) == 'V') && Character.isDigit(s.charAt(1))) {
            s = s.substring(1);
        }
        if (!STARTS_DIGIT.matcher(s).matches() && !STARTS_MC_DIGIT.matcher(s).matches()) {
            return null;
        }
        if (ENDS_CUT.matcher(s).matches()) {
            return null;
        }
        boolean bareNew = BARE_NEW_MC.matcher(s).matches();
        boolean bareOld = BARE_OLD_MC.matcher(s).matches();
        String mc = null;
        Matcher m = MC_PREFIX.matcher(s);
        if (m.find()) {
            mc = m.group(1);
            s = s.substring(m.end());
        }
        m = MC_SUFFIX.matcher(s);
        if (m.find()) {
            if (mc == null) {
                mc = m.group(1);
            }
            s = s.substring(0, m.start());
        }
        int plus = s.indexOf('+');
        if (plus >= 0) {
            String meta = s.substring(plus + 1);
            if (mc == null) {
                Matcher any = MC_ANY.matcher("+" + meta);
                if (any.find()) {
                    mc = any.group(1);
                }
            }
            s = s.substring(0, plus);
            if (PRE_META.matcher(meta).find()) {
                s += "-" + meta.split("\\+")[0];
            }
        }
        Matcher c = CORE.matcher(s);
        if (!c.find()) {
            return null;
        }
        List<Long> nums = new ArrayList<>();
        for (String p : c.group().split("\\.")) {
            nums.add(Long.parseLong(p));
        }
        String rest = s.substring(c.end());
        if (SINGLE_LETTER.matcher(rest).matches()) {
            long letter = Character.toLowerCase(rest.charAt(0)) - 96;
            return new Parsed(mc, bareNew, bareOld, nums, RANK_LETTER, List.of(letter));
        }
        if (rest.isEmpty()) {
            return new Parsed(mc, bareNew, bareOld, nums, RANK_RELEASE, List.of());
        }
        if (!QUALIFIER_START.matcher(rest).matches()) {
            return new Parsed(mc, bareNew, bareOld, nums, RANK_UNKNOWN, List.of());
        }
        Integer rank = null;
        List<Long> q = new ArrayList<>();
        for (String t : SPLIT.split(rest.toLowerCase(Locale.ROOT))) {
            if (t.isEmpty()) {
                continue;
            }
            if (DIGITS.matcher(t).matches()) {
                if (rank == null) {
                    return new Parsed(mc, bareNew, bareOld, nums, RANK_UNKNOWN, List.of());
                }
                q.add(Long.parseLong(t));
                continue;
            }
            if (IGNORE.contains(t)) {
                continue;
            }
            if (rank == null && RANK.containsKey(t)) {
                rank = RANK.get(t);
                continue;
            }
            return new Parsed(mc, bareNew, bareOld, nums, RANK_UNKNOWN, List.of());
        }
        return new Parsed(mc, bareNew, bareOld, nums, rank == null ? RANK_RELEASE : rank, q);
    }

    private static int cmpList(List<Long> x, List<Long> y) {
        int n = Math.max(x.size(), y.size());
        for (int i = 0; i < n; i++) {
            long a = i < x.size() ? x.get(i) : 0;
            long b = i < y.size() ? y.get(i) : 0;
            if (a != b) {
                return a < b ? -1 : 1;
            }
        }
        return 0;
    }
}
