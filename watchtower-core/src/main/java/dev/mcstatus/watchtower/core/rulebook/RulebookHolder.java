package dev.mcstatus.watchtower.core.rulebook;

/**
 * Holds rulebook state (spec 9.4, ruling D10, R65 RUL-03). The state lives in {@link Slots}, an instance, so a
 * test can own a private set. The running JVM uses one process instance, {@link #shared()}, and the static
 * methods here are one-line calls on it, so the core readers ({@code AdviceRules}, {@code RulebookText},
 * {@code CrashRuleRegistry}, {@code IntelligencePackCatalog}, {@code StatusLimits}) and the server's
 * {@code RulebookRuntime} still share it. No other main class keeps a static {@link RulebookService} or
 * {@link Rulebook}, except {@code RulebookService}'s own lazy built-in book.
 *
 * <p>Java cannot hold a static and an instance method of the same name and signature in one class, so the
 * instance type is the nested {@code Slots}; its methods carry the same names.
 *
 * <p>Slots:
 * <ul>
 *   <li>the installed service: the live rulebook, or null before startup installs one;</li>
 *   <li>the built-in service: the jar's book, read once per instance and then always the same object. The crash
 *       rule pause carry keys on it, so it must never change;</li>
 *   <li>the pack words service: the book the intelligence pack words are swapped into. It starts from the
 *       built-in book but is its own object, so a pack swap never reaches the built-in crash or advice rules;</li>
 *   <li>the text book: the book whose words {@link RulebookText} says. The live service's swaps set it;</li>
 *   <li>the migrated book: the book the last rule id migration ran for (the server's reload step).</li>
 * </ul>
 */
public final class RulebookHolder {

    private static final Slots SHARED = new Slots();

    private RulebookHolder() {
    }

    /** The process holder every static method here calls. */
    public static Slots shared() {
        return SHARED;
    }

    /** Makes this the live service. Null clears it. */
    public static void install(RulebookService service) {
        SHARED.install(service);
    }

    /** Clears the live service, but only if it is this one (a newer install stays). */
    public static void uninstall(RulebookService service) {
        SHARED.uninstall(service);
    }

    /** The live service, or null when none is installed. */
    public static RulebookService installed() {
        return SHARED.installed();
    }

    /** The live service, or the built-in service before any install. Never null. */
    public static RulebookService current() {
        return SHARED.current();
    }

    /** The built-in rulebook service, read from the jar once per JVM. Every call returns the same object. */
    public static RulebookService builtin() {
        return SHARED.builtin();
    }

    /** The service the intelligence pack words live in, made from the built-in book on first use. */
    public static RulebookService packWords() {
        return SHARED.packWords();
    }

    /** Makes this book's text the live text. Null goes back to the built-in text. */
    public static void installText(Rulebook book) {
        SHARED.installText(book);
    }

    /** The book whose text is live, or null when none is installed. */
    public static Rulebook installedText() {
        return SHARED.installedText();
    }

    /** Records the book the last rule id migration ran for. */
    public static void markMigrated(Rulebook book) {
        SHARED.markMigrated(book);
    }

    /** The book the last rule id migration ran for, or null. */
    public static Rulebook lastMigrated() {
        return SHARED.lastMigrated();
    }

    /** One set of rulebook slots. */
    public static final class Slots {

        private volatile RulebookService installed;
        private volatile RulebookService builtin;
        private volatile RulebookService packWords;
        private volatile Rulebook text;
        private volatile Rulebook migrated;

        Slots() {
        }

        public synchronized void install(RulebookService service) {
            installed = service;
        }

        public synchronized void uninstall(RulebookService service) {
            if (installed == service) {
                installed = null;
            }
        }

        public RulebookService installed() {
            return installed;
        }

        public RulebookService current() {
            RulebookService s = installed;
            return s != null ? s : builtin();
        }

        public RulebookService builtin() {
            RulebookService s = builtin;
            if (s == null) {
                synchronized (this) {
                    s = builtin;
                    if (s == null) {
                        s = RulebookService.builtin();
                        builtin = s;
                    }
                }
            }
            return s;
        }

        public RulebookService packWords() {
            RulebookService s = packWords;
            if (s == null) {
                synchronized (this) {
                    s = packWords;
                    if (s == null) {
                        s = RulebookService.builtin();
                        packWords = s;
                    }
                }
            }
            return s;
        }

        public void installText(Rulebook book) {
            text = book;
        }

        public Rulebook installedText() {
            return text;
        }

        public void markMigrated(Rulebook book) {
            migrated = book;
        }

        public Rulebook lastMigrated() {
            return migrated;
        }
    }
}
