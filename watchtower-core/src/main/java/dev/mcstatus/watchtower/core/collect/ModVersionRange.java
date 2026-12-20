package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.rulebook.VersionCompare;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses common Forge/NeoForge Maven-style version ranges from mods.toml
 * ({@code [1.0,)}, {@code (1.0,2.0]}, exact versions, comma-separated unions).
 */
public final class ModVersionRange {

    public enum Match {
        SATISFIED,
        NOT_SATISFIED,
        UNKNOWN
    }

    private static final Pattern BOUNDED = Pattern.compile(
            "^([\\[(])\\s*([^,\\]\\)]*)\\s*,\\s*([^,\\]\\)]*)\\s*([\\])])$");

    private final List<Constraint> constraints;
    private final boolean unparseable;

    private ModVersionRange(List<Constraint> constraints, boolean unparseable) {
        this.constraints = constraints;
        this.unparseable = unparseable;
    }

    public static ModVersionRange parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ModVersionRange(List.of(), true);
        }
        List<Constraint> parts = new ArrayList<>();
        for (String piece : splitUnion(raw.strip())) {
            Constraint c = parseOne(piece.strip());
            if (c == null) {
                return new ModVersionRange(List.of(), true);
            }
            parts.add(c);
        }
        if (parts.isEmpty()) {
            return new ModVersionRange(List.of(), true);
        }
        return new ModVersionRange(List.copyOf(parts), false);
    }

    public boolean unparseable() {
        return unparseable;
    }

    public Match contains(String version) {
        if (unparseable) {
            return Match.UNKNOWN;
        }
        if (version == null || version.isBlank()) {
            return Match.UNKNOWN;
        }
        if (constraints.stream().anyMatch(Any.class::isInstance)) {
            return Match.SATISFIED;
        }
        if ("?".equals(version)) {
            return Match.UNKNOWN;
        }
        ComparableVersion installed = ComparableVersion.tryParse(version);
        if (installed == null) {
            return Match.UNKNOWN;
        }
        for (Constraint c : constraints) {
            Match m = c.matches(installed);
            if (m == Match.SATISFIED) {
                return Match.SATISFIED;
            }
            if (m == Match.UNKNOWN) {
                return Match.UNKNOWN;
            }
        }
        return Match.NOT_SATISFIED;
    }

    /** Formats common Maven-style version ranges into plain English for owner-facing messages. */
    public static String describePlain(String raw) {
        if (raw == null || raw.isBlank()) {
            return "any version";
        }
        String trimmed = raw.strip();
        if ("*".equals(trimmed) || "[*]".equals(trimmed) || "(,)".equals(trimmed) || "[,]".equals(trimmed)) {
            return "any version";
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && !trimmed.contains(",")) {
            String inner = trimmed.substring(1, trimmed.length() - 1).strip();
            return inner.isEmpty() ? trimmed : inner;
        }
        Matcher m = BOUNDED.matcher(trimmed);
        if (m.matches()) {
            boolean lowerInc = "[".equals(m.group(1));
            boolean upperInc = "]".equals(m.group(4));
            String lower = m.group(2).strip();
            String upper = m.group(3).strip();
            if (!lower.isEmpty() && upper.isEmpty()) {
                return lowerInc ? lower + " or newer" : "newer than " + lower;
            }
            if (lower.isEmpty() && !upper.isEmpty()) {
                return upperInc ? upper + " or older" : "older than " + upper;
            }
            if (!lower.isEmpty()) {
                if (lower.equals(upper) && lowerInc && upperInc) {
                    return lower;
                }
                String lowerText = lowerInc ? lower + " or newer" : "newer than " + lower;
                if (lowerInc && upperInc) {
                    return lower + " to " + upper;
                }
                String upperText = upperInc ? "up to " + upper : "before " + upper;
                return lowerText + " (" + upperText + ")";
            }
        }
        return trimmed;
    }

    private static List<String> splitUnion(String raw) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '[' || ch == '(') {
                depth++;
                cur.append(ch);
            } else if (ch == ']' || ch == ')') {
                depth = Math.max(0, depth - 1);
                cur.append(ch);
            } else if (ch == ',' && depth == 0) {
                if (!cur.isEmpty()) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(ch);
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur.toString());
        }
        return out;
    }

    private static Constraint parseOne(String piece) {
        if (piece == null || piece.isBlank()) {
            return null;
        }
        if ("*".equals(piece) || "[*]".equals(piece)) {
            return new Any();
        }
        if (piece.startsWith("[") && piece.endsWith("]") && !piece.contains(",")) {
            String inner = piece.substring(1, piece.length() - 1).strip();
            ComparableVersion exact = ComparableVersion.tryParse(inner);
            return exact == null ? null : new Exact(exact);
        }
        Matcher m = BOUNDED.matcher(piece);
        if (m.matches()) {
            boolean lowerInclusive = "[".equals(m.group(1));
            boolean upperInclusive = "]".equals(m.group(4));
            String lowerRaw = m.group(2).strip();
            String upperRaw = m.group(3).strip();
            if (lowerRaw.isEmpty() && upperRaw.isEmpty()) {
                return new Any();
            }
            ComparableVersion lower = lowerRaw.isEmpty() ? null : ComparableVersion.tryParse(lowerRaw);
            ComparableVersion upper = upperRaw.isEmpty() ? null : ComparableVersion.tryParse(upperRaw);
            if ((!lowerRaw.isEmpty() && lower == null) || (!upperRaw.isEmpty() && upper == null)) {
                return null;
            }
            return new Bounded(lower, lowerInclusive, upper, upperInclusive);
        }
        ComparableVersion exact = ComparableVersion.tryParse(piece);
        if (exact == null) {
            return null;
        }
        return new Exact(exact);
    }

    private interface Constraint {
        Match matches(ComparableVersion version);
    }

    private record Any() implements Constraint {
        @Override
        public Match matches(ComparableVersion version) {
            return Match.SATISFIED;
        }
    }

    private record Exact(ComparableVersion version) implements Constraint {
        @Override
        public Match matches(ComparableVersion installed) {
            return switch (installed.compareTo(version)) {
                case EQUAL -> Match.SATISFIED;
                case INCOMPARABLE -> Match.UNKNOWN;
                default -> Match.NOT_SATISFIED;
            };
        }
    }

    private record Bounded(
            ComparableVersion lower,
            boolean lowerInclusive,
            ComparableVersion upper,
            boolean upperInclusive) implements Constraint {
        @Override
        public Match matches(ComparableVersion installed) {
            if (lower != null) {
                VersionCompare.Result cmp = installed.compareTo(lower);
                if (cmp == VersionCompare.Result.INCOMPARABLE) {
                    return Match.UNKNOWN;
                }
                if (cmp == VersionCompare.Result.LESS || (cmp == VersionCompare.Result.EQUAL && !lowerInclusive)) {
                    return Match.NOT_SATISFIED;
                }
            }
            if (upper != null) {
                VersionCompare.Result cmp = installed.compareTo(upper);
                if (cmp == VersionCompare.Result.INCOMPARABLE) {
                    return Match.UNKNOWN;
                }
                if (cmp == VersionCompare.Result.GREATER || (cmp == VersionCompare.Result.EQUAL && !upperInclusive)) {
                    return Match.NOT_SATISFIED;
                }
            }
            return Match.SATISFIED;
        }
    }

    /** A version string held for ordering; the ordering itself is {@link VersionCompare}'s (R13 D12). */
    static final class ComparableVersion {
        private final String raw;

        private ComparableVersion(String raw) {
            this.raw = raw;
        }

        static ComparableVersion tryParse(String raw) {
            if (raw == null || raw.isBlank() || raw.chars().noneMatch(Character::isLetterOrDigit)) {
                return null;
            }
            return new ComparableVersion(raw.strip());
        }

        VersionCompare.Result compareTo(ComparableVersion o) {
            return VersionCompare.compare(raw, o.raw);
        }
    }
}
