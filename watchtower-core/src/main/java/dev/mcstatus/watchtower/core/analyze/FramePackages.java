package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Class-name prefixes that belong to the game, the loader or a shared library, never to a mod. */
public final class FramePackages {

    private static final Logger LOG = Logger.getLogger(FramePackages.class.getName());

    private static final class Holder {
        static final List<String> PREFIXES = load();

        private static List<String> load() {
            List<String> raw = LimitResolver.bookOnly(RulebookService.builtinBook())
                    .list("list.frames.framework_prefixes");
            if (raw.isEmpty()) {
                LOG.log(Level.WARNING, "The framework frame list (list.frames.framework_prefixes) is missing "
                        + "or empty, so library frames will be blamed on mods.");
            }
            return raw.stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        }
    }

    private FramePackages() {
    }

    /** The lower-case prefixes in force. */
    public static List<String> prefixes() {
        return Holder.PREFIXES;
    }

    private static final Pattern HIDDEN_CLASS = Pattern.compile("/0x[0-9a-fA-F]+");

    /** Drops the address a lambda or other hidden class carries after a slash ({@code X$$Lambda/0x00007f..run}). */
    public static String stripHiddenClassAddress(String text) {
        return text == null ? "" : HIDDEN_CLASS.matcher(text).replaceAll("");
    }

    /**
     * The class (and method) part of a frame location: the text after the last slash. Real frames carry
     * a module prefix such as {@code TRANSFORMER/mod@1/}, {@code MC-BOOTSTRAP/module@1/},
     * {@code LAYER PLUGIN/module@1/}, {@code platform/module@1/} or {@code java.base@21/}.
     */
    public static String classPart(String frameLocation) {
        if (frameLocation == null) {
            return "";
        }
        String s = stripHiddenClassAddress(frameLocation);
        return s.substring(s.lastIndexOf('/') + 1);
    }

    /** True when the class sits under a framework prefix. A slash counts as a dot; case is ignored. */
    public static boolean isFramework(String className) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        String c = className.replace('/', '.').toLowerCase(Locale.ROOT);
        for (String p : Holder.PREFIXES) {
            if (c.startsWith(p)) {
                return true;
            }
        }
        return false;
    }
}
