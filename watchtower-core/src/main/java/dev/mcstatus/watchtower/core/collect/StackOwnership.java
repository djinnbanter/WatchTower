package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.analyze.FramePackages;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Universal JVM, NeoForge, and Mixin ownership rules behind {@link CrashStack}.
 * Keeps all blame-ownership guards (reflection probes, RegistryDataLoader mixin bystanders,
 * top-down / inner-cause Mixin injector resolution, linkage Receiver extraction, foreign-thread detectors,
 * StackOverflowError cycle pairs, and ModConfigSpec inner-frame attribution) in one pure module with zero mod names.
 * The DR twin is {@code web/dr-viewer/analyze/crashStack.js}.
 */
public final class StackOwnership {

    public static final String THREAD_DETECTOR_LIST = "list.mods.thread_detector";

    private static final String REGISTRY_DATA_LOADER = "net.minecraft.resources.RegistryDataLoader";
    private static final String METHOD_HANDLES_LOOKUP = "java.lang.invoke.MethodHandles$Lookup";
    private static final Pattern TRANSFORMER_TOKEN = Pattern.compile(
            "TRANSFORMER/([a-z][\\w-]*)@[^/\\s]+/", Pattern.CASE_INSENSITIVE);
    private static final Pattern CURRENT_THREAD = Pattern.compile(
            "(?i)\\bcurrent\\s*:\\s*[\"']?([^\"',;\\)\\]\\r\\n]+)");
    private static final Pattern FOREIGN_THREAD_HINT = Pattern.compile(
            "(?i)\\b(?:wrong thread|multiple threads|different thread|off[- ]thread)\\b");
    private static final Pattern WORKER_THREAD_CLASS = Pattern.compile(
            "(?:ForkJoinPool|ThreadPoolExecutor|CompletableFuture|Worker)");
    private static final Set<String> GENERIC_PACKAGE_ROOTS = Set.of(
            "com", "org", "net", "io", "dev", "me", "co", "uk", "de", "fr", "ru", "cn", "jp",
            "ca", "au", "nl", "pl", "se", "br", "in", "gg", "mc", "xyz", "info", "biz", "edu", "gov");

    private StackOwnership() {
    }

    /**
     * True for reflection and dynamic lookup frames whose calling mod only probed for a class, method, field,
     * constructor, or annotation (for example compatibility or side checks), rather than owning the failing target.
     */
    public static boolean isReflectionLookupFrame(CrashStack.Frame frame) {
        if (frame == null || frame.cls() == null) {
            return false;
        }
        String cls = frame.cls();
        String method = frame.method() == null ? "" : frame.method();
        if ("java.lang.Class".equals(cls)) {
            return method.startsWith("getDeclaredMethod")
                    || method.startsWith("getMethod")
                    || method.startsWith("getDeclaredField")
                    || method.startsWith("getField")
                    || method.startsWith("getDeclaredConstructor")
                    || method.startsWith("getConstructor")
                    || method.startsWith("getAnnotation")
                    || method.startsWith("getDeclaredAnnotation")
                    || "forName".equals(method)
                    || "forName0".equals(method);
        }
        if (cls.startsWith("java.lang.reflect.")) {
            return true;
        }
        if (METHOD_HANDLES_LOOKUP.equals(cls)) {
            return "findClass".equals(method)
                    || "accessClass".equals(method)
                    || method.startsWith("findStatic")
                    || method.startsWith("findVirtual")
                    || method.startsWith("findSpecial")
                    || method.startsWith("findConstructor")
                    || method.startsWith("findGetter")
                    || method.startsWith("findSetter")
                    || method.startsWith("findVarHandle")
                    || method.startsWith("unreflect")
                    || method.startsWith("resolve");
        }
        return false;
    }

    /**
     * True when {@code frame} is a Mixin handler or {@code RegistryDataLoaderMixin} frame immediately adjacent to
     * {@code net.minecraft.resources.RegistryDataLoader.load} in the same stack block. Such a mixin is a bystander
     * wrapping datapack registry loading so element parsing owns the error.
     */
    public static boolean isRegistryDataLoaderMixin(CrashStack.Frame frame, List<CrashStack.Frame> context) {
        if (frame == null || context == null || context.isEmpty()) {
            return false;
        }
        boolean isHandler = frame.handler() != null;
        boolean isMixinClass = frame.cls() != null && frame.cls().endsWith("RegistryDataLoaderMixin");
        if (!isHandler && !isMixinClass) {
            return false;
        }
        for (int i = 0; i < context.size(); i++) {
            CrashStack.Frame candidate = context.get(i);
            if (candidate != frame && !frame.equals(candidate)) {
                continue;
            }
            if (isHandler && isAdjacentToRegistryDataLoaderLoad(context, i)) {
                return true;
            }
            if (isMixinClass && (isAdjacentToRegistryDataLoaderLoad(context, i)
                    || (i + 1 < context.size() && context.get(i + 1) != null
                    && context.get(i + 1).handler() != null && isAdjacentToRegistryDataLoaderLoad(context, i + 1)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAdjacentToRegistryDataLoaderLoad(List<CrashStack.Frame> context, int index) {
        return (index + 1 < context.size() && isRegistryDataLoaderLoad(context.get(index + 1)))
                || (index - 1 >= 0 && isRegistryDataLoaderLoad(context.get(index - 1)));
    }

    private static boolean isRegistryDataLoaderLoad(CrashStack.Frame frame) {
        return frame != null && REGISTRY_DATA_LOADER.equals(frame.cls()) && "load".equals(frame.method());
    }

    /**
     * Resolves Mixin handler ownership across exception blocks, inspecting inner {@code Caused by:} blocks first
     * (so inner mixin handlers win over outer {@code ModLoadingException} wrappers). {@code WRAPPING} injectors
     * ({@code redirect}, {@code wrapoperation}, {@code wrapmethod}, {@code wrapwithcondition}) are treated as culpable
     * when they are the topmost non-vanilla mod frame, and pass-through when another mod's direct frame sits above them.
     */
    public static CrashStack.Owner resolveTopMixinOwnership(List<CrashStack.Block> blocks) {
        return resolveTopMixinOwnership(blocks, null);
    }

    static CrashStack.Owner resolveTopMixinOwnership(List<CrashStack.Block> blocks, Set<String> installed) {
        if (blocks == null || blocks.isEmpty()) {
            return CrashStack.Owner.NONE;
        }
        Set<String> known = installed == null || installed.isEmpty() ? null : installed;
        Set<String> explicit = CrashStack.explicitIdsFromBlocks(blocks);
        for (int b = blocks.size() - 1; b >= 0; b--) {
            CrashStack.Block block = blocks.get(b);
            if (hasForeignThreadDetector(block.head(), block.frames())) {
                return CrashStack.Owner.UNCLEAR;
            }
            List<CrashStack.Frame> frames = block.frames();
            for (int i = 0; i < frames.size(); i++) {
                CrashStack.Frame f = frames.get(i);
                if (isRegistryDataLoaderMixin(f, frames)) {
                    continue;
                }
                if (isReflectionLookupFrame(f)) {
                    return CrashStack.Owner.UNCLEAR;
                }
                if (CrashStack.isJdkFrame(f.cls())) {
                    continue;
                }
                if (f.handler() != null) {
                    String id = CrashStack.handlerId(f);
                    if (id == null) {
                        continue;
                    }
                    if (known != null && !known.contains(id)) {
                        return CrashStack.Owner.UNCLEAR;
                    }
                    // Topmost non-vanilla mod frame reached before any direct mod frame: both normal and WRAPPING injectors own it.
                    return new CrashStack.Owner(id, false);
                }
                if (CrashStack.isSameClassMixinHelper(f, i, frames, known)) {
                    continue;
                }
                if (CrashStack.addedByUnknown(f, known)) {
                    return CrashStack.Owner.UNCLEAR;
                }
                String put = CrashStack.addedOwner(f, known, explicit);
                if (put != null) {
                    return CrashStack.Owner.NONE;
                }
                String directId = CrashStack.frameOwner(f);
                if (directId != null) {
                    // Another mod's direct frame sits above any wrapping or inner mixin handlers below it.
                    return CrashStack.Owner.NONE;
                }
                if (CrashStack.isBusDispatchFrame(f)) {
                    return CrashStack.Owner.UNCLEAR;
                }
                if (f.id() == null && !FramePackages.isFramework(f.cls()) && !CrashStack.isLibraryLayer(f.place())) {
                    return CrashStack.Owner.UNCLEAR;
                }
            }
        }
        return CrashStack.Owner.NONE;
    }

    /**
     * True when a reflection lookup frame sits above a non-framework frame in the same block, meaning the stack
     * only probed a class/member by reflection and ownership is unclear even when no non-library mod id was named.
     */
    static boolean hasReflectionCaller(CrashStack.Stack stack) {
        if (stack == null || stack.blocks().isEmpty()) {
            return false;
        }
        for (int b = stack.blocks().size() - 1; b >= 0; b--) {
            boolean sawReflection = false;
            for (CrashStack.Frame f : stack.blocks().get(b).frames()) {
                if (isReflectionLookupFrame(f)) {
                    sawReflection = true;
                    continue;
                }
                if (sawReflection && f.cls() != null && !FramePackages.isFramework(f.cls())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Resolves a linkage error's target or receiver mod from an exception line (and any attached {@code TRANSFORMER/<id>@}
     * frames in the snippet). Extracts {@code Receiver class} (or {@code Missing implementation ... of abstract class})
     * and matches against {@code TRANSFORMER/<id>@} package ownership even inside a shared 2-segment vendor prefix
     * (requiring at least 3 shared package segments so unrelated 2-segment siblings never match).
     */
    public static String resolveLinkageTargetMod(String exceptionLine) {
        if (exceptionLine == null || exceptionLine.isBlank()) {
            return null;
        }
        Map<String, String> packages = CrashStack.packageOwners(exceptionLine);
        String receiver = resolveAbstractMethodReceiverClass(exceptionLine);
        if (receiver != null && !FramePackages.isFramework(receiver)) {
            String exact = packages.get(CrashStack.packageOf(receiver));
            if (exact != null && !CrashStack.notAnOwner(exact)) {
                return exact;
            }
            String sub = resolveSharedSubpackageOwner(receiver, packages);
            if (sub != null) {
                return sub;
            }
        }
        Matcher m = TRANSFORMER_TOKEN.matcher(exceptionLine);
        while (m.find()) {
            String id = m.group(1).toLowerCase(Locale.ROOT);
            if (!CrashStack.notAnOwner(id)) {
                return id;
            }
        }
        return null;
    }

    /**
     * Extracts the lacking receiver class on an {@code AbstractMethodError}: prefers {@code Receiver class <cls>},
     * falling back to {@code of abstract class <cls>} / {@code of class <cls>} when HotSpot reports
     * {@code Missing implementation of resolved method ... of abstract class <cls>}.
     */
    static String resolveAbstractMethodReceiverClass(String head) {
        if (head == null || head.isEmpty()) {
            return null;
        }
        String impl = CrashStack.classAfter(head, "Receiver class ");
        if (impl != null) {
            return impl;
        }
        if (head.contains("AbstractMethodError") || head.contains("Missing implementation")) {
            impl = CrashStack.classAfter(head, " of abstract class ");
            if (impl == null) {
                impl = CrashStack.classAfter(head, " of class ");
            }
        }
        return impl;
    }

    /**
     * Resolves {@code cls} against {@code packages} when both share at least 3 leading package segments (for example
     * {@code com.b1n_ry.yigd.*}) and map to a single non-wrapper owner. Two-segment parent packages ({@code com.ex})
     * are never matched here so distinct sibling mods sharing a studio prefix stay separated.
     */
    static String resolveSharedSubpackageOwner(String cls, Map<String, String> packages) {
        if (cls == null || packages == null || packages.isEmpty()) {
            return null;
        }
        String pkg = CrashStack.packageOf(cls);
        if (pkg.isEmpty()) {
            return null;
        }
        String[] clsParts = pkg.split("\\.");
        if (clsParts.length < 3) {
            return null;
        }
        String prefix3 = clsParts[0] + "." + clsParts[1] + "." + clsParts[2];
        Set<String> owners = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : packages.entrySet()) {
            String id = entry.getValue();
            if (id == null || CrashStack.notAnOwner(id)) {
                continue;
            }
            String p = entry.getKey();
            if (p.equals(prefix3) || p.startsWith(prefix3 + ".")) {
                owners.add(id);
            }
        }
        return owners.size() == 1 ? owners.iterator().next() : null;
    }

    /**
     * True when two classes belong to the same mod root package: either their 1st segment is a non-generic mod
     * namespace or they share at least 3 leading segments. Used when receiver and interface belong to one mod
     * family and a caller mod broke the contract.
     */
    static boolean sameRootModPackage(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        if (pa.length < 2 || pb.length < 2) {
            return false;
        }
        if (pa[0].equals(pb[0]) && !GENERIC_PACKAGE_ROOTS.contains(pa[0].toLowerCase(Locale.ROOT))) {
            return true;
        }
        return pa.length >= 3 && pb.length >= 3 && pa[0].equals(pb[0]) && pa[1].equals(pb[1]) && pa[2].equals(pb[2]);
    }

    /**
     * Detects 1-mod self-loops (e.g. {@code ["cataclysm"]}) or 2-mod alternating conflict pairs
     * (e.g. {@code ["mod_a", "mod_b"]}) in a {@code StackOverflowError} stack. Returns an empty list when no clear
     * 1-mod or 2-mod repeating cycle exists or an unknown mixin sits in the loop.
     */
    public static List<String> detectOverflowCycleMods(List<CrashStack.Frame> frames) {
        return detectOverflowCycleMods(frames, null, frames == null ? Set.of() : CrashStack.explicitIds(frames));
    }

    static List<String> detectOverflowCycleMods(List<CrashStack.Frame> frames, Set<String> installed, Set<String> explicit) {
        if (frames == null || frames.isEmpty()) {
            return List.of();
        }
        Set<Integer> wrapped = CrashStack.wrappedFrames(frames);
        Map<String, Integer> places = new HashMap<>();
        Map<String, String> owners = new HashMap<>();
        Set<String> own = new HashSet<>();
        int most = 0;
        for (int i = 0; i < frames.size(); i++) {
            CrashStack.Frame f = frames.get(i);
            if (f == null) {
                continue;
            }
            most = Math.max(most, places.merge(f.place(), 1, Integer::sum));
            String id = CrashStack.handlerId(f);
            if (id == null) {
                id = CrashStack.addedOwner(f, installed, explicit);
            }
            boolean unknown = id == null && CrashStack.addedByUnknown(f, installed);
            if (id == null) {
                id = unknown ? "?" : CrashStack.frameOwner(f);
            }
            if (id != null) {
                owners.put(f.place(), id);
                if (!unknown && !wrapped.contains(i)) {
                    own.add(f.place());
                }
            }
        }
        Set<String> inLoop = new LinkedHashSet<>();
        Set<String> proven = new LinkedHashSet<>();
        for (CrashStack.Frame f : frames) {
            if (f == null) {
                continue;
            }
            String id = owners.get(f.place());
            if (id == null) {
                continue;
            }
            int n = places.get(f.place());
            if (n >= 2 && n * 10 >= most) {
                inLoop.add(id);
                if (n * 2 >= most && own.contains(f.place())) {
                    proven.add(id);
                }
            }
        }
        if (inLoop.contains("?")) {
            return List.of();
        }
        if ((inLoop.size() == 1 && proven.size() == 1) || (inLoop.size() == 2 && proven.size() == 2)) {
            return List.copyOf(proven);
        }
        return List.of();
    }

    /**
     * Resolves the first non-NeoForge/non-Guava mod frame (or Mixin handler) immediately below
     * {@code ModConfigSpec$ConfigValue.get} or {@code getRaw}, avoiding outer event/IMC dispatchers.
     */
    public static String resolveModConfigSpecOwner(List<CrashStack.Frame> frames) {
        return resolveModConfigSpecOwner(frames, null, frames == null ? Set.of() : CrashStack.explicitIds(frames));
    }

    static String resolveModConfigSpecOwner(List<CrashStack.Frame> frames, Set<String> installed, Set<String> explicit) {
        if (frames == null || frames.isEmpty()) {
            return null;
        }
        Set<String> known = installed == null || installed.isEmpty() ? null : installed;
        boolean sawConfigSpec = false;
        for (CrashStack.Frame f : frames) {
            if (f == null || f.cls() == null) {
                continue;
            }
            if (isModConfigSpecGet(f)) {
                sawConfigSpec = true;
                continue;
            }
            if (!sawConfigSpec) {
                if (isConfigPreambleFrame(f)) {
                    continue;
                }
                return null;
            }
            if (isConfigPreambleFrame(f)) {
                continue;
            }
            if (f.handler() != null) {
                String id = CrashStack.handlerId(f);
                return id != null && (known == null || known.contains(id)) ? id : null;
            }
            String added = CrashStack.addedOwner(f, known, explicit);
            if (added != null) {
                return added;
            }
            if (CrashStack.addedByUnknown(f, known)) {
                return null;
            }
            String direct = CrashStack.frameOwner(f);
            if (direct != null) {
                return direct;
            }
            if (f.id() != null) {
                // Skip wrappers/frame libraries between ConfigValue.get and the calling mod.
                continue;
            }
            return null;
        }
        return null;
    }

    private static boolean isModConfigSpecGet(CrashStack.Frame f) {
        String cls = f.cls();
        return (cls.endsWith("ConfigSpec$ConfigValue")
                || "net.neoforged.neoforge.common.ModConfigSpec$ConfigValue".equals(cls)
                || "net.minecraftforge.common.ForgeConfigSpec$ConfigValue".equals(cls))
                && ("get".equals(f.method()) || "getRaw".equals(f.method()));
    }

    private static boolean isConfigPreambleFrame(CrashStack.Frame f) {
        String cls = f.cls();
        return CrashStack.isJdkFrame(cls)
                || cls.startsWith("com.google.common.")
                || cls.endsWith("ConfigSpec$ConfigValue")
                || FramePackages.isFramework(cls);
    }

    /**
     * True when {@code exceptionLine} or {@code frames} hits a thread-safety guard class listed in YAML
     * {@code list.mods.thread_detector} AND indicates execution from a foreign (non-Server/non-main) thread.
     */
    public static boolean hasForeignThreadDetector(String exceptionLine, List<CrashStack.Frame> frames) {
        List<String> detectors = threadDetectors();
        if (detectors.isEmpty()) {
            return false;
        }
        if (!matchesThreadDetector(exceptionLine, frames, detectors)) {
            return false;
        }
        if (exceptionLine != null) {
            Matcher m = CURRENT_THREAD.matcher(exceptionLine);
            if (m.find()) {
                return !isMainServerThread(m.group(1));
            }
            if (FOREIGN_THREAD_HINT.matcher(exceptionLine).find()) {
                return true;
            }
        }
        if (frames != null) {
            for (CrashStack.Frame f : frames) {
                if (f != null && f.cls() != null && WORKER_THREAD_CLASS.matcher(f.cls()).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<String> threadDetectors() {
        RulebookService service = RulebookHolder.current();
        Rulebook book = service != null ? service.current() : null;
        List<String> items = book != null ? book.lists().get(THREAD_DETECTOR_LIST) : null;
        return items == null ? List.of() : items;
    }

    private static boolean matchesThreadDetector(String exceptionLine, List<CrashStack.Frame> frames, List<String> detectors) {
        for (String token : detectors) {
            if (token == null || token.isBlank()) {
                continue;
            }
            if (exceptionLine != null && exceptionLine.contains(token)) {
                return true;
            }
            if (frames != null) {
                for (CrashStack.Frame f : frames) {
                    if (f != null && ((f.cls() != null && f.cls().contains(token))
                            || (f.place() != null && f.place().contains(token)))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isMainServerThread(String threadName) {
        if (threadName == null) {
            return false;
        }
        String low = threadName.strip().toLowerCase(Locale.ROOT);
        return "server thread".equals(low) || "main".equals(low);
    }
}
