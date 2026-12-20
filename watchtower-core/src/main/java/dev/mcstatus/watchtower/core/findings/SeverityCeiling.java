package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The one place that says how loud a rule that is not built-in may be. Issue, insight and advice results
 * stop at {@code warning}; a {@code critical} from an official or local rule is lowered to it and marked
 * {@code capped: true}. A crash result has no severity, so nothing is capped there. Nothing else is lowered.
 * The Desk-side twin is {@code SEVERITY_CEILING} in {@code web/dr-viewer/analyze/rulebook/runner.js}.
 */
public final class SeverityCeiling {

    private SeverityCeiling() {}

    /** The highest severity a non-built-in rule of this kind may show, or null when the kind has no severity. */
    public static String forKind(RuleKind kind) {
        return switch (kind) {
            case CRASH -> null;
            case ISSUE, INSIGHT, ADVICE -> "warning";
        };
    }

    /** Returns new findings. The input list and its findings are not changed. */
    public static List<Finding> cap(RuleKind kind, List<Finding> findings) {
        String ceiling = forKind(kind);
        if (ceiling == null) {
            return findings;
        }
        List<Finding> out = new ArrayList<>(findings.size());
        for (Finding f : findings) {
            Object sev = f.result().get("severity");
            if (f.source() != Source.BUILTIN && sev instanceof String s
                    && "critical".equals(s.toLowerCase(Locale.ROOT))) {
                Map<String, Object> result = new LinkedHashMap<>(f.result());
                result.put("severity", ceiling);
                result.put("capped", Boolean.TRUE);
                out.add(new Finding(f.ruleId(), f.showsOn(), f.priority(), result, f.text(), f.data(),
                        f.source(), f.rulebookVersion(), f.matchedFacts(), f.summaryUsesRawText()));
            } else {
                out.add(f);
            }
        }
        return out;
    }
}
