package dev.mcstatus.watchtower.core.intel;

import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class IntelligencePackCatalog {

    private static final String BUILTIN_RESOURCE = "intel/watchtower-builtin.json";
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(IntelligencePackCatalog.class.getName());

    private static volatile Words words = new Words(null, List.of());

    /** The pack words read out of one rulebook. The book never changes, so the words are kept with it. */
    private record Words(Rulebook book, List<IntelligencePackSchema.Rule> rules) {}

    private IntelligencePackCatalog() {}

    /**
     * The live rulebook: the built-in rules plus the rules converted from the active pack. The pack words
     * are read from here, so a pack and the other sources of rules share this one book.
     */
    public static RulebookService service() {
        return RulebookHolder.packWords();
    }

    public static void install(IntelligencePackSchema.LoadResult pack) {
        if (pack == null) {
            clearActive();
            return;
        }
        dev.mcstatus.watchtower.core.rulebook.LoadResult converted;
        try {
            converted = LegacyIntelPackConverter.convert(pack);
        } catch (RuntimeException e) {
            // A converter bug must never stop the server from running. No pack words are used.
            LOG.warning("Could not read pack " + pack.packId() + " into the rulebook ("
                    + e.getClass().getSimpleName() + "). Its wording is not used.");
            clearActive();
            return;
        }
        try {
            for (String w : LegacyIntelPackConverter.droppedRuleWarnings(pack.packId(), pack.rules())) {
                LOG.warning(w);
            }
        } catch (RuntimeException e) {
            LOG.warning("Could not check pack " + pack.packId() + " for rules the rulebook cannot carry ("
                    + e.getClass().getSimpleName() + "). The pack is used as it is.");
        }
        replacePackRules(converted.book().rules());
    }

    public static void clearActive() {
        replacePackRules(List.of());
    }

    public static List<IntelligencePackSchema.Rule> activeRules() {
        Rulebook book = service().current();
        Words w = words;
        if (w.book() == book) {
            return w.rules();
        }
        List<IntelligencePackSchema.Rule> read = List.copyOf(LegacyIntelPackConverter.wordsOf(book));
        words = new Words(book, read);
        return read;
    }

    /**
     * Swaps in a book with every old pack rule removed and the given ones added. Other rules stay.
     * Until the rulebook sources merge (R3) this is the only writer of the live book, so the lock is enough.
     */
    private static synchronized void replacePackRules(List<Rule> packRules) {
        RulebookService s = service();
        Rulebook cur = s.current();
        List<Rule> rules = new ArrayList<>();
        for (Rule r : cur.rules()) {
            if (!LegacyIntelPackConverter.isPackRule(r)) {
                rules.add(r);
            }
        }
        rules.addAll(packRules);
        Set<String> facts = new LinkedHashSet<>();
        rules.forEach(r -> facts.addAll(r.factsRead()));
        s.swap(new Rulebook(cur.id(), cur.version(), rules, cur.limits(), cur.lists(), cur.text(), facts,
                cur.minWatchtower(), cur.maxWatchtower()));
    }

    public static List<IntelligencePackSchema.LoadResult> loadBuiltin() {
        try {
            ClassLoader cl = IntelligencePackCatalog.class.getClassLoader();
            try (InputStream in = cl.getResourceAsStream(BUILTIN_RESOURCE)) {
                if (in == null) {
                    return List.of();
                }
                String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return List.of(IntelligencePackSchema.parse(json));
            }
        } catch (Exception e) {
            return List.of();
        }
    }
}
