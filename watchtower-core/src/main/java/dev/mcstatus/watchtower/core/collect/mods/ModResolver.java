package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Maps a stack frame class or a captured word to exactly one installed mod id, or to none.
 * The hints are the rulebook list {@code list.frames.namespaces}; library ids come from {@code list.mods.library} and {@code list.mods.server_library}.
 * A frame names a mod only when exactly one installed, non-library id is a candidate. Two candidates, none, or only
 * a library name no mod. This class holds no wording and is not a hot class.
 */
public final class ModResolver {

    public static final String NAMESPACE_LIST = "list.frames.namespaces";
    public static final String LIBRARY_LIST = "list.mods.library";
    /** Libraries for blame only (Patchouli, Moonlight and others); the client-only scorer does not read this list. */
    public static final String SERVER_LIBRARY_LIST = "list.mods.server_library";
    /** Ids whose frames never name a mod. Joined with LIBRARY_LIST here; the client-side scorer reads only LIBRARY_LIST. */
    public static final String FRAME_LIBRARY_LIST = "list.mods.frame_library";
    public static final String STOP_LIST = "list.frames.namespace_stops";
    /** Ids that sit between mods and the game. A frame of theirs never names the cause of a crash. */
    public static final String WRAPPER_LIST = "list.mods.wrapper";
    /** Ids a mixin handler name never names: loader parts and optimisers that hook code every mod runs through. */
    public static final String HANDLER_SKIP_LIST = "list.mods.handler_skip";

    /** The answer for one frame: an id, or none. {@code ambiguous} tells "two ids fit" from "no id fits". */
    public record Resolution(String id, boolean ambiguous) {
    }

    private static final String WORD = "[a-z0-9_]+";

    private final Map<String, List<String>> hints;
    private final Set<String> library;
    private final Set<String> stops;
    private final Set<String> frameLibrary;
    private final Set<String> wrapper;
    private final Set<String> handlerSkip;

    private ModResolver(Map<String, List<String>> hints, Set<String> library, Set<String> stops,
                        Set<String> frameLibrary, Set<String> wrapper, Set<String> handlerSkip) {
        this.hints = hints;
        this.library = library;
        this.stops = stops;
        this.frameLibrary = frameLibrary;
        this.wrapper = wrapper;
        this.handlerSkip = handlerSkip;
    }

    private static final class Holder {
        static final ModResolver BUILTIN = of(
                RulebookService.builtinBook().lists().get(NAMESPACE_LIST),
                RulebookService.builtinBook().lists().get(STOP_LIST),
                lowerIds(RulebookService.builtinBook().lists().get(LIBRARY_LIST),
                        RulebookService.builtinBook().lists().get(SERVER_LIBRARY_LIST)),
                lowerIds(RulebookService.builtinBook().lists().get(FRAME_LIBRARY_LIST)),
                lowerIds(RulebookService.builtinBook().lists().get(WRAPPER_LIST)),
                lowerIds(RulebookService.builtinBook().lists().get(HANDLER_SKIP_LIST)));
    }

    /** The built-in book's lists, read once. */
    public static ModResolver builtin() {
        return Holder.BUILTIN;
    }

    /** True when the id is in list.mods.wrapper: a layer between mods and the game, never the cause of a crash. */
    public boolean isWrapper(String id) {
        return id != null && wrapper.contains(id.toLowerCase(Locale.ROOT));
    }

    /** True when the id is in list.mods.frame_library: its frames never name the mod that broke a crash. */
    public boolean isFrameLibrary(String id) {
        return id != null && frameLibrary.contains(id.toLowerCase(Locale.ROOT));
    }

    /** True when list.mods.handler_skip holds the id, or an item that ends in * and starts it. */
    public boolean isHandlerSkipped(String id) {
        if (id == null) {
            return false;
        }
        String low = id.toLowerCase(Locale.ROOT);
        if (handlerSkip.contains(low)) {
            return true;
        }
        for (String item : handlerSkip) {
            if (item.endsWith("*") && low.startsWith(item.substring(0, item.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the id is a library: in list.mods.library, list.mods.server_library or list.mods.frame_library. Used to skip a library's own
     * frame when reading a TRANSFORMER id. The frame list is kept apart so a mod that only lives in it still resolves
     * from its own package.
     */
    public boolean isLibrary(String id) {
        if (id == null) {
            return false;
        }
        String low = id.toLowerCase(Locale.ROOT);
        return library.contains(low) || frameLibrary.contains(low);
    }

    /** A bad item is skipped; {@link #problems(List)} reports it. */
    public static ModResolver of(List<String> namespaceItems, Set<String> libraryIds) {
        return of(namespaceItems, List.of(), libraryIds);
    }

    /** Same, with the stop words: a package segment equal to one, and every later segment, is never a candidate. */
    public static ModResolver of(List<String> namespaceItems, List<String> stopWords, Set<String> libraryIds) {
        return of(namespaceItems, stopWords, libraryIds, Set.of(), Set.of(), Set.of());
    }

    @SafeVarargs
    private static Set<String> lowerIds(java.util.Collection<String>... lists) {
        Set<String> out = new HashSet<>();
        for (java.util.Collection<String> ids : lists) {
            if (ids != null) {
                for (String id : ids) {
                    if (id != null) {
                        out.add(id.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        return out;
    }

    private static ModResolver of(List<String> namespaceItems, List<String> stopWords, Set<String> libraryIds,
                                  Set<String> frameLibrary, Set<String> wrapper, Set<String> handlerSkip) {
        Map<String, List<String>> map = new HashMap<>();
        for (String item : orEmpty(namespaceItems)) {
            if (!itemProblems(item).isEmpty()) {
                continue;
            }
            String[] p = item.trim().split(" +");
            List<String> ids = map.computeIfAbsent(p[0], k -> new ArrayList<>());
            for (int i = 1; i < p.length; i++) {
                if (!ids.contains(p[i])) {
                    ids.add(p[i]);
                }
            }
        }
        Set<String> lib = lowerIds(libraryIds);
        Set<String> stop = new HashSet<>();
        for (String w : orEmpty(stopWords)) {
            if (stopProblem(w) == null) {
                stop.add(w.trim());
            }
        }
        return new ModResolver(map, lib, stop, frameLibrary, wrapper, handlerSkip);
    }

    /**
     * Same as {@link #resolveFrame(String, Set)} for the {@code pkg.Class.method} text a near= pattern captures (no
     * parenthesis). The resolver cuts a frame at its parenthesis and drops the method name, so one is added here.
     */
    public String resolveFrameClass(String qualifiedMethod, Set<String> installed) {
        return qualifiedMethod == null ? null : resolveFrame(qualifiedMethod + "(", installed);
    }

    /** The one installed mod a frame class points at, or null. Package segments 1, 2 and 3 are read, up to a stop word. */
    public String resolveFrame(String frameClass, Set<String> installed) {
        return resolveFrameDetail(frameClass, installed).id();
    }

    /**
     * Same, asking the jar class index first. The index answer is used only when it names exactly one installed,
     * non-library mod for the frame's package; otherwise (no index, cold index, no owner, two owners) the two-argument
     * rules decide. The index owner beats a direct segment match: the class really ships in that jar.
     */
    public String resolveFrame(String frameClass, Set<String> installed, JarClassIndex index) {
        return resolveFrameDetail(frameClass, installed, index).id();
    }

    /** Like {@link #resolveFrameDetail(String, Set)}, with the index step of the three-argument {@code resolveFrame}. */
    public Resolution resolveFrameDetail(String frameClass, Set<String> installed, JarClassIndex index) {
        if (frameClass == null || installed == null || installed.isEmpty()) {
            return NONE;
        }
        if (index != null) {
            String pkg = packagePath(frameClass);
            if (pkg != null) {
                Set<String> inst = lower(installed);
                Set<String> owners = new LinkedHashSet<>();
                for (String id : index.modsOwningPackage(pkg)) {
                    String low = id == null ? "" : id.toLowerCase(Locale.ROOT);
                    if (inst.contains(low) && !library.contains(low)) {
                        owners.add(low);
                    }
                }
                if (owners.size() == 1) {
                    return new Resolution(owners.iterator().next(), false);
                }
            }
        }
        return resolveFrameDetail(frameClass, installed);
    }

    /** The package of a frame class as a slash path, or null when the frame has no package. */
    private static String packagePath(String frameClass) {
        String cls = frameClass.trim();
        if (cls.startsWith("at ")) {
            cls = cls.substring(3).trim();
        }
        int paren = cls.indexOf('(');
        if (paren >= 0) {
            cls = cls.substring(0, paren);
            int dot = cls.lastIndexOf('.');
            if (dot >= 0) {
                cls = cls.substring(0, dot);
            }
        }
        int dollar = cls.indexOf('$');
        if (dollar >= 0) {
            cls = cls.substring(0, dollar);
        }
        int last = cls.lastIndexOf('.');
        return last <= 0 ? null : cls.substring(0, last).replace('.', '/');
    }

    /** Like {@link #resolveFrame}, and says whether a null answer means two or more ids fit. */
    public Resolution resolveFrameDetail(String frameClass, Set<String> installed) {
        if (frameClass == null || installed == null || installed.isEmpty()) {
            return NONE;
        }
        return resolve(candidateSegments(frameClass), lower(installed));
    }

    /**
     * The package segments of a frame that may name a mod: segments 1 to 3, never the class name, up to the first stop
     * word. Callers that need the same window as the resolver use this instead of splitting the frame again.
     */
    public List<String> candidateSegments(String frameClass) {
        List<String> words = new ArrayList<>();
        if (frameClass == null) {
            return words;
        }
        String cls = frameClass.trim();
        if (cls.startsWith("at ")) {
            cls = cls.substring(3).trim();
        }
        int paren = cls.indexOf('(');
        if (paren >= 0) {
            cls = cls.substring(0, paren);
            int dot = cls.lastIndexOf('.');
            if (dot >= 0) {
                cls = cls.substring(0, dot);
            }
        }
        int dollar = cls.indexOf('$');
        if (dollar >= 0) {
            cls = cls.substring(0, dollar);
        }
        String[] seg = cls.toLowerCase(Locale.ROOT).split("\\.");
        // The last segment is the class name, never a package.
        for (int i = 1; i <= 3 && i < seg.length - 1; i++) {
            if (stops.contains(seg[i])) {
                break;
            }
            words.add(seg[i]);
        }
        return words;
    }

    /**
     * The one installed mod a captured logger word means, or null. A word that is an installed id names it, library
     * or not: a library that logs under its own name is the source of its own line. Otherwise spaces and hyphens
     * fold to {@code _}, and the word with every separator removed must match exactly one installed id with its
     * separators removed (two such ids name none). Namespace hints come last.
     */
    public String resolveWord(String word, Set<String> installed) {
        if (word == null || installed == null || installed.isEmpty()) {
            return null;
        }
        String w = word.trim().toLowerCase(Locale.ROOT);
        Set<String> inst = lower(installed);
        if (inst.contains(w)) {
            return w;
        }
        String folded = bare(w);
        if (!folded.isEmpty()) {
            Set<String> same = new LinkedHashSet<>();
            for (String id : inst) {
                if (bare(id).equals(folded)) {
                    same.add(id);
                }
            }
            if (same.size() == 1) {
                return same.iterator().next();
            }
            if (same.size() > 1) {
                return null;
            }
        }
        return resolve(List.of(w), inst).id();
    }

    /** The word with every space, hyphen and underscore removed. */
    private static String bare(String s) {
        return s.replaceAll("[ _\\-]+", "");
    }

    /**
     * The one installed mod a dotted logger names: the frame reader first, and when it finds no candidate at all
     * (none, not two), the first segment if it is an installed, non-library id.
     */
    public String resolveLoggerFrame(String rawLogger, Set<String> installed) {
        if (rawLogger == null || installed == null || installed.isEmpty()) {
            return null;
        }
        Resolution res = resolveFrameDetail(rawLogger, installed);
        if (res.id() != null || res.ambiguous()) {
            return res.id();
        }
        String first = rawLogger.trim().toLowerCase(Locale.ROOT);
        int dot = first.indexOf('.');
        if (dot <= 0) {
            return null;
        }
        first = first.substring(0, dot);
        return !library.contains(first) && lower(installed).contains(first) ? first : null;
    }

    /** A lower-cased copy, so an installed id with capitals still matches. The given set is not changed. */
    private static Set<String> lower(Set<String> ids) {
        Set<String> out = new HashSet<>();
        for (String id : ids) {
            if (id != null) {
                out.add(id.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    /**
     * A word that is an installed id is direct evidence: if it leaves exactly one non-library id, that id is the
     * answer, and two or more name none. Hints are read only when no word is a direct non-library match.
     */
    private Resolution resolve(List<String> words, Set<String> installed) {
        Set<String> direct = new LinkedHashSet<>();
        boolean anyDirect = false;
        for (String w : words) {
            if (installed.contains(w)) {
                anyDirect = true;
                if (!library.contains(w)) {
                    direct.add(w);
                }
            }
        }
        // A word that is an installed id, library or not, is direct evidence, so no hint is read.
        if (anyDirect) {
            return direct.size() == 1 ? new Resolution(direct.iterator().next(), false)
                    : direct.isEmpty() ? NONE : new Resolution(null, true);
        }
        Set<String> hinted = new LinkedHashSet<>();
        for (String w : words) {
            for (String id : hints.getOrDefault(w, List.of())) {
                if (installed.contains(id) && !library.contains(id)) {
                    hinted.add(id);
                }
            }
        }
        return hinted.size() == 1 ? new Resolution(hinted.iterator().next(), false)
                : hinted.isEmpty() ? NONE : new Resolution(null, true);
    }

    private static final Resolution NONE = new Resolution(null, false);

    /** Item-shape problems of the namespace list, one line each. */
    public static List<String> problems(List<String> namespaceItems) {
        List<String> out = new ArrayList<>();
        for (String item : orEmpty(namespaceItems)) {
            out.addAll(itemProblems(item));
        }
        return out;
    }

    /** Shape problems of the stop-word list, one line each. */
    public static List<String> stopProblems(List<String> stopWords) {
        List<String> out = new ArrayList<>();
        for (String w : orEmpty(stopWords)) {
            String p = stopProblem(w);
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }

    private static String stopProblem(String w) {
        return w != null && w.trim().matches(WORD) ? null
                : STOP_LIST + ": '" + w + "' is not one word of lower-case letters, digits and _.";
    }

    private static List<String> itemProblems(String item) {
        String[] p = item == null ? new String[0] : item.trim().split(" +");
        if (p.length < 2) {
            return List.of(NAMESPACE_LIST + ": '" + item + "' needs a package word and at least one mod id.");
        }
        for (String w : p) {
            if (!w.matches(WORD)) {
                return List.of(NAMESPACE_LIST + ": '" + item + "' has '" + w
                        + "', which is not lower-case letters, digits and _.");
            }
        }
        return List.of();
    }

    private static List<String> orEmpty(List<String> l) {
        return l == null ? List.of() : l;
    }
}
