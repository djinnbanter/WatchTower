package dev.mcstatus.watchtower.core.rulebook;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Which facts may fill a crash rule summary that goes on the crash row. The names are knowledge, so they live in
 * the built-in rulebook list {@code list.crash.summary_safe_facts}; this class only reads it. A missing or empty
 * list allows nothing, so every placeholder counts as raw text.
 */
final class CrashSummaryFacts {

    private static final Logger LOG = Logger.getLogger(CrashSummaryFacts.class.getName());

    private static final class Holder {
        static final List<String> SAFE = load();

        private static List<String> load() {
            List<String> raw = LimitResolver.bookOnly(RulebookService.builtinBook())
                    .list("list.crash.summary_safe_facts");
            if (raw.isEmpty()) {
                LOG.log(Level.WARNING, "The safe crash summary fact list (list.crash.summary_safe_facts) is missing "
                        + "or empty, so crash rule sentences will be left off the crash rows.");
            }
            return raw;
        }
    }

    private CrashSummaryFacts() {
    }

    /**
     * True when {@code name} may appear in a crash summary: listed (a trailing .* is a prefix) or a number or
     * yes/no fact. Types come only from the jar's own catalogue, never from a bundle's declared facts.
     */
    static boolean allows(String name) {
        for (String s : Holder.SAFE) {
            if (s.endsWith(".*") ? name.startsWith(s.substring(0, s.length() - 1)) : name.equals(s)) {
                return true;
            }
        }
        FactType t = FactCatalogue.builtin().get(name).map(FactCatalogue.FactDef::type).orElse(null);
        return t == FactType.NUMBER || t == FactType.YES_NO;
    }
}
