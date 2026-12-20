package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FramePackages;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;

import java.util.ArrayList;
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
 * Reads the thrown stack of a crash report or of one log entry: the exception, its "Caused by" blocks and their frames.
 * The innermost block is the code that threw. Nothing here names a mod by a word of a package: an owner is the id of a
 * TRANSFORMER/id@version frame, or the id a mixin handler name carries. A frame with no id gives only its class
 * ({@link #firstClass}), which the jar class index may know (LL4 task 10 round 4). The DR twin is crashStack.js.
 */
public final class CrashStack {

    private static final Set<String> PLATFORM_IDS = Set.of("minecraft", "neoforge", "forge", "fabricloader", "java", "mc-bootstrap");
    private static final int MAX_LINE = 2000;
    /** The most lines of one stack that are read. A stack that goes on after them names no mod. */
    public static final int MAX_LINES = 5000;
    private static final int MAX_HELPERS = 4;
    private static final Pattern FRAME = Pattern.compile("^[ \\t]*at\\s+((?:[A-Z]+(?: [A-Z]+)*/)?[^\\s(]+)\\(");
    private static final Pattern THREAD_HEAD = Pattern.compile(
            "^\\s*(?:Threads:\\s*)?(?:\"([^\"]+)\"[^\\n]*(?:\\bId=\\d|\\bprio=\\d|\\btid=0x|\\bnid=|\\s#\\d)|#\\d+\\s+\"([^\"]+)\")");
    private static final Pattern TRANSFORMER = Pattern.compile("^TRANSFORMER/([a-z][\\w-]*)@[^/\\s]+/", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEAD = Pattern.compile(
            "^(?:[A-Za-z_$][\\w$]{0,99}\\.){1,20}[A-Za-z_$][\\w$]{0,99}(?:Exception|Error|Throwable)\\b");
    private static final Pattern HANDLER = Pattern.compile(
            "(?<![A-Za-z])([A-Za-z]{1,40})\\$[a-z]{2,4}\\d{3}\\$([a-z][a-z0-9_]{0,63})\\$");
    /** These injectors run the code of the game or of another mod inside the handler, so only the top frame is the mod's own. */
    private static final Set<String> WRAPPING = Set.of("redirect", "wrapoperation", "wrapmethod", "wrapwithcondition");
    /**
     * An exception of Java's own file, network, database or archive code, at the start of a head or after the one that wraps
     * it. A class that is only a word of the message (Cannot invoke "java.io.File.exists()") is none.
     */
    private static final Pattern HOST_ERROR = Pattern.compile(
            "(?:^|[\\s:])java\\.(?:(?:io|nio|net|sql|util\\.zip)\\.(?:\\w+\\.){0,4}\\w+(?:Exception|Error)|util\\.concurrent\\.TimeoutException)\\b"
                    + "|OutOfMemoryError");
    private static final Pattern CLASS_NAME = Pattern.compile("^[A-Za-z_$][\\w$]{0,99}(?:\\.[A-Za-z_$][\\w$]{0,99}){1,20}$");
    private static final Pattern JDK = Pattern.compile("^(?:java|javax|jdk|sun)\\.");
    private static final Pattern OVERFLOW = Pattern.compile("\\bStackOverflowError\\b");
    private static final Pattern CAST = Pattern.compile("\\bClassCastException\\b");
    private static final Pattern COMPILER_METHOD = Pattern.compile("^(?:lambda|access)\\$");

    private CrashStack() {
    }

    /** One frame: the place as written, its class and method, the id of its TRANSFORMER prefix, and its mixin handler. */
    public record Frame(String place, String cls, String method, String id, String handler, String injector) {
    }

    /** One exception with its frames. */
    public record Block(String head, List<Frame> frames) {
    }

    /** The blocks of one stack, outermost first, and the frames of the stacks suppressed under them. */
    public record Stack(List<Block> blocks, List<Frame> suppressed) {
        private Block last() {
            return blocks.isEmpty() ? null : blocks.get(blocks.size() - 1);
        }
    }

    /** unclear: two or more mods are in the way and none is proven, so no later reader may pick one of them. */
    public record Owner(String id, boolean unclear) {
        static final Owner NONE = new Owner(null, false);
        static final Owner UNCLEAR = new Owner(null, true);
    }

    /**
     * The thread name of a line that opens a thread in a dump, or null. Three forms: the one of the game's watchdog
     * ({@code "Server thread" prio=8 Id=42 WAITING}), of jstack ({@code "Server thread" #31 prio=5 tid=0x2 waiting}) and of
     * a jcmd dump file ({@code #31 "Server thread"}).
     */
    public static String threadOfLine(String line) {
        Matcher m = THREAD_HEAD.matcher(cut(line));
        return m.find() ? m.group(1) != null ? m.group(1) : m.group(2) : null;
    }

    private static Frame frameOf(String place) {
        String path = FramePackages.classPart(place);
        int dot = path.lastIndexOf('.');
        String method = dot > 0 ? path.substring(dot + 1) : "";
        Matcher t = TRANSFORMER.matcher(place);
        Matcher h = HANDLER.matcher(method);
        boolean handler = h.find();
        return new Frame(place, dot > 0 ? path.substring(0, dot) : path, method,
                t.find() ? t.group(1).toLowerCase(Locale.ROOT) : null,
                handler ? h.group(2) : null, handler ? h.group(1).toLowerCase(Locale.ROOT) : null);
    }

    private static String cut(String line) {
        return line == null ? "" : line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line;
    }

    /** The frame of a place as a stack writes it. */
    static Frame placeFrame(String place) {
        return frameOf(place);
    }

    /** The frame a line of a stack holds, or null. */
    public static Frame frameOfLine(String line) {
        Matcher m = FRAME.matcher(cut(line));
        return m.find() && m.group(1).indexOf('.') > 0 ? frameOf(m.group(1)) : null;
    }

    /**
     * The blocks of the first stack in the lines. A "Caused by:" line starts a block. The frames of suppressed stacks are
     * kept apart.
     */
    public static Stack read(List<String> lines) {
        List<Block> out = new ArrayList<>();
        List<Frame> hung = new ArrayList<>();
        boolean suppressed = false;
        Block open = null;
        for (int i = 0; i < lines.size() && i < MAX_LINES; i++) {
            String line = cut(lines.get(i));
            if (line.startsWith("-- ") || line.startsWith("A detailed walkthrough")) {
                break;
            }
            if (line.startsWith("Caused by:")) {
                open = new Block(line.substring("Caused by:".length()).strip(), new ArrayList<>());
                out.add(open);
                suppressed = false;
                continue;
            }
            String text = line.strip();
            if (open == null && HEAD.matcher(text).find()) {
                open = new Block(text, new ArrayList<>());
                out.add(open);
                continue;
            }
            if (text.startsWith("Suppressed:")) {
                suppressed = true;
                continue;
            }
            Frame f = frameOfLine(line);
            if (f == null) {
                continue;
            }
            if (suppressed) {
                hung.add(f);
                continue;
            }
            if (open == null) {
                open = new Block("", new ArrayList<>());
                out.add(open);
            }
            open.frames().add(f);
        }
        return new Stack(out, hung);
    }

    /** The lines of a report from its Description on, where the thrown stack stands. A text with no Description is read whole. */
    public static List<String> reportLines(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i) != null && lines.get(i).startsWith("Description:")) {
                return lines.subList(i + 1, lines.size());
            }
        }
        return lines;
    }

    /** True for the game, the loader, a wrapper and a frame library: such an id is never the owner of a crash. */
    public static boolean notAnOwner(String id) {
        return id == null || PLATFORM_IDS.contains(id) || ModResolver.builtin().isWrapper(id)
                || ModResolver.builtin().isFrameLibrary(id);
    }

    /** The mod a frame belongs to by its TRANSFORMER prefix, or null. */
    static String frameOwner(Frame f) {
        // A handler in a class of another mod is the code of the mod in its name, not of the class.
        return notAnOwner(f.id()) || FramePackages.isFramework(f.cls())
                || f.handler() != null && !f.handler().equals(f.id()) ? null : f.id();
    }

    /** The mods of some frames, in stack order, each once. */
    public static List<String> owners(List<Frame> frames) {
        Set<String> out = new LinkedHashSet<>();
        for (Frame f : frames) {
            String id = frameOwner(f);
            if (id != null) {
                out.add(id);
            }
        }
        return List.copyOf(out);
    }

    private static final Pattern MOD_WORD = Pattern.compile("^[a-z][a-z0-9_]{1,63}$");
    private static final Pattern KOTLIN_METHOD = Pattern.compile("\\$(?:default|lambda|suspendImpl|\\d)");

    /** The word before the first $ of a method that is not the compiler's: a mixin names its methods so (alphamod$tick). */
    static String addedWord(Frame f) {
        int at = f.handler() != null || COMPILER_METHOD.matcher(f.method()).find() || f.method().startsWith("mixinextras$")
                ? -1 : f.method().indexOf('$');
        return at < 0 ? null : f.method().substring(0, at);
    }

    static boolean inGame(Frame f) {
        return f.cls().startsWith("net.minecraft.");
    }

    /**
     * The mod that put a method into a class of the game, the loader or another mod, by the word before its $. The word is
     * free, so it counts only when it is the id of an installed mod, or a handler of the same stack spells it. A frame with no
     * id and a method of the Kotlin compiler (create$default) say nothing.
     */
    static String addedOwner(Frame f, Set<String> installed, Set<String> explicit) {
        String word = addedWord(f);
        return word != null && !word.isEmpty() && !word.equals(f.id()) && (f.id() != null || inGame(f))
                && (installed != null && installed.contains(word) || explicit.contains(word))
                && (inGame(f) || !KOTLIN_METHOD.matcher(f.method()).find()) && !notAnOwner(word) ? word : null;
    }

    /** True when a mixin nobody can be told put the method there, so no mod is proven by the frame or by one below it. */
    static boolean addedByUnknown(Frame f, Set<String> installed) {
        return inGame(f) ? addedWord(f) != null : frameOwner(f) != null && addedByOther(f, installed);
    }

    /** True when a mixin of another mod, or one that cannot be told, put this method into a class of the frame's mod. */
    private static boolean addedByOther(Frame f, Set<String> installed) {
        String word = addedWord(f);
        if (word == null || word.equals(f.id()) || !MOD_WORD.matcher(word).find()) {
            return false;
        }
        return installed != null && !installed.isEmpty() ? installed.contains(word) : !KOTLIN_METHOD.matcher(f.method()).find();
    }

    static String handlerId(Frame f) {
        return f.handler() != null && !notAnOwner(f.handler()) && !ModResolver.builtin().isHandlerSkipped(f.handler())
                ? f.handler() : null;
    }

    static boolean isJdkFrame(String cls) {
        return cls != null && JDK.matcher(cls).find();
    }

    static boolean isBusDispatchFrame(Frame f) {
        return f != null && BUS.matcher(f.cls()).find() && !REGISTERS.matcher(f.method()).find();
    }

    static boolean isLibraryLayer(String place) {
        return place != null && LIBRARY_LAYER.matcher(place).find();
    }

    /**
     * True when {@code f} is a mixin-injected {@code @Unique} helper on a non-game class whose immediate non-JDK
     * callee/caller frame below it in the same class is a Mixin handler belonging to an installed mod.
     */
    static boolean isSameClassMixinHelper(Frame f, int index, List<Frame> frames, Set<String> installed) {
        if (f == null || f.handler() != null || inGame(f) || addedWord(f) == null) {
            return false;
        }
        for (int j = index + 1; j < frames.size(); j++) {
            Frame next = frames.get(j);
            if (isJdkFrame(next.cls())) {
                continue;
            }
            if (!f.cls().equals(next.cls())) {
                return false;
            }
            if (next.handler() != null) {
                String id = handlerId(next);
                return id != null && (installed == null || installed.isEmpty() || installed.contains(id));
            }
            if (addedWord(next) == null) {
                return false;
            }
        }
        return false;
    }

    /** True when the innermost exception is a StackOverflowError. */
    public static boolean isStackOverflow(Stack stack) {
        return stack.last() != null && OVERFLOW.matcher(stack.last().head()).find();
    }

    /**
     * A stack overflow names a mod only when a place of that mod repeats as the loop does: at least twice, and at least
     * half as often as the place that repeats most. A frame seen once says who was called, not who called itself without
     * end. No other mod may have a place in the loop, counted from a tenth of that number. A handler that wraps a call of
     * the game stays on the stack for a loop of the game, so it and the code it ran are no proof.
     */
    private static Owner overflowOwner(Stack stack, Set<String> installed) {
        List<String> cycle = StackOwnership.detectOverflowCycleMods(
                stack.last().frames(), installed, explicitIds(stack));
        return cycle.size() == 1 ? new Owner(cycle.get(0), false) : new Owner(null, true);
    }

    /** The handlers that wrap a call, and the frames of the same mod (with what runs between them) above each. */
    static Set<Integer> wrappedFrames(List<Frame> frames) {
        Set<Integer> out = new HashSet<>();
        for (int i = 0; i < frames.size(); i++) {
            Frame f = frames.get(i);
            if (f.handler() == null || !WRAPPING.contains(f.injector())) {
                continue;
            }
            out.add(i);
            for (int j = i - 1; j >= 0; j--) {
                Frame up = frames.get(j);
                boolean same = f.handler().equals(up.id()) && up.handler() == null;
                if (!same && !JDK.matcher(up.cls()).find() && !up.cls().startsWith("com.llamalad7.")) {
                    break;
                }
                out.add(j);
            }
        }
        return out;
    }

    private static final Pattern JOINED = Pattern.compile("\\b(?:CompletionException|ExecutionException|ModLoading\\w*)");

    /**
     * The loader hangs the failures of its worker threads on one exception as suppressed stacks. Only then is a suppressed
     * stack the failure, and one mod in all of them is named. Any other suppressed stack came after the failure.
     */
    public static Owner suppressedOwner(Stack stack) {
        return suppressedOwner(stack, null);
    }

    /** Same, with the mod ids of the server when they are known. */
    public static Owner suppressedOwner(Stack stack, Set<String> installed) {
        List<String> ids = joined(stack.last()) ? owners(stack.suppressed()) : List.of();
        if (ids.isEmpty()) {
            return Owner.NONE;
        }
        // The same guards as any other stack: one mod, and nothing of another above it.
        Owner o = ids.size() == 1 && !hostError(stack) ? framesOwner(stack.suppressed(), installed, true) : null;
        return o != null && ids.get(0).equals(o.id()) ? o : Owner.UNCLEAR;
    }

    private static boolean joined(Block b) {
        return b != null && (JOINED.matcher(b.head()).find()
                || !b.frames().isEmpty() && b.frames().get(0).cls().startsWith("net.neoforged.fml.DeferredWorkQueue"));
    }

    /** A class cast with two or more mods below a top frame that is no mod's proves neither of them. */
    private static boolean castUnclear(Stack stack, Set<String> installed, Set<String> explicit) {
        Block b = stack.last();
        return b != null && !b.frames().isEmpty() && CAST.matcher(b.head()).find()
                && owners(b.frames()).size() > 1 && frameOwner(b.frames().get(0)) == null
                && addedOwner(b.frames().get(0), installed, explicit) == null;
    }

    static String packageOf(String cls) {
        int dot = cls.lastIndexOf('.');
        return dot < 0 ? "" : cls.substring(0, dot);
    }

    /** package to the one mod whose TRANSFORMER frame is in exactly that package. A package seen under two ids maps to null. */
    static Map<String, String> packageOwners(String text) {
        Map<String, String> out = new HashMap<>();
        for (String line : text.split("\\R")) {
            Frame f = frameOfLine(line);
            if (f == null || f.id() == null || PLATFORM_IDS.contains(f.id())) {
                continue;
            }
            String pkg = packageOf(f.cls());
            out.put(pkg, out.containsKey(pkg) && !f.id().equals(out.get(pkg)) ? null : f.id());
        }
        return out;
    }

    private static String className(String word) {
        String w = word;
        if (w.startsWith("'") || w.startsWith("\"")) {
            w = w.substring(1);
        }
        for (int i = 0; i < 3 && !w.isEmpty() && "'\".,".indexOf(w.charAt(w.length() - 1)) >= 0; i++) {
            w = w.substring(0, w.length() - 1);
        }
        return CLASS_NAME.matcher(w).find() ? w : null;
    }

    /** The class name after a marker, or null. */
    static String classAfter(String text, String marker) {
        int at = text.indexOf(marker);
        if (at < 0) {
            return null;
        }
        String rest = text.substring(at + marker.length()).strip();
        int end = rest.indexOf(' ');
        return className(end < 0 ? rest : rest.substring(0, end));
    }

    private static String vendor(String cls) {
        String[] p = cls.split("\\.", 3);
        return p.length < 2 ? cls : p[0] + "." + p[1];
    }

    /** True when two classes share their first two package words, so both may be parts of one mod. */
    static boolean sameVendor(String a, String b) {
        return vendor(a).equals(vendor(b));
    }

    /**
     * A missing method at the top of the innermost exception, or null. NoSuchMethodError: the caller (owner of the frame
     * that made the call) and the class that lacks the method. AbstractMethodError: the class that lacks the method and
     * the interface it was asked through. An owner is proven by a TRANSFORMER frame in exactly the same package.
     */
    public static JsonObject linkError(Stack stack, String text, Set<String> installed) {
        Block b = stack.last();
        if (b == null) {
            return null;
        }
        String head = b.head();
        boolean noMethod = head.startsWith("java.lang.NoSuchMethodError");
        if (!noMethod && !head.startsWith("java.lang.AbstractMethodError")) {
            return null;
        }
        Map<String, String> packages = packageOwners(text);
        JsonObject out = new JsonObject();
        out.addProperty("kind", noMethod ? "no_such_method" : "abstract_method");
        Frame top = b.frames().isEmpty() ? null : b.frames().get(0);
        if (noMethod) {
            if (top != null) {
                String id = top.id();
                if (top.handler() != null) {
                    String hooked = handlerId(top);
                    id = hooked != null && (installed.isEmpty() || installed.contains(hooked)) ? hooked : null;
                }
                String put = addedOwner(top, installed, explicitIds(stack));
                if (put != null || addedByUnknown(top, installed)) {
                    id = put;
                }
                if (id != null && !PLATFORM_IDS.contains(id) && !ModResolver.builtin().isWrapper(id)) {
                    out.addProperty("caller", id);
                }
            }
            int colon = head.indexOf(':');
            int paren = head.indexOf('(');
            String before = colon < 0 || paren < colon ? "" : head.substring(colon + 1, paren).strip();
            String word = before.substring(before.lastIndexOf(' ') + 1);
            int dot = word.lastIndexOf('.');
            String cls = dot > 0 ? className(word.substring(0, dot)) : null;
            // A class with the caller's own first two package words may be the caller's own, so nothing is said about it.
            if (cls != null && top != null && !FramePackages.isFramework(cls) && !sameVendor(cls, top.cls())) {
                putOwner(out, "target", cls, packages);
            }
            return out;
        }
        String impl = StackOwnership.resolveAbstractMethodReceiverClass(head);
        String api = classAfter(head, " of interface ");
        if (api == null) {
            api = classAfter(head, " of abstract class ");
        }
        if (api == null) {
            api = classAfter(head, " of class ");
        }
        if (impl != null && !FramePackages.isFramework(impl)) {
            putOwner(out, "receiver", impl, packages);
            if (!out.has("receiver")) {
                String sub = StackOwnership.resolveSharedSubpackageOwner(impl, packages);
                if (sub != null) {
                    out.addProperty("receiver", sub);
                }
            }
        }
        if (api != null && impl != null && !FramePackages.isFramework(api) && !sameVendor(impl, api)) {
            putOwner(out, "target", api, packages);
        }
        if (!out.has("receiver") && !out.has("target") && top != null && impl != null && api != null
                && !FramePackages.isFramework(impl) && !FramePackages.isFramework(api)
                && StackOwnership.sameRootModPackage(impl, api)) {
            String callerId = topFrameOwner(top, stack, installed);
            if (callerId != null) {
                out.addProperty("caller", callerId);
            }
        }
        return out;
    }

    private static String topFrameOwner(Frame top, Stack stack, Set<String> installed) {
        if (top == null) {
            return null;
        }
        String id = top.id();
        if (top.handler() != null) {
            String hooked = handlerId(top);
            id = hooked != null && (installed == null || installed.isEmpty() || installed.contains(hooked)) ? hooked : null;
        }
        String put = addedOwner(top, installed, explicitIds(stack));
        if (put != null || addedByUnknown(top, installed)) {
            id = put;
        }
        return id != null && !PLATFORM_IDS.contains(id) && !ModResolver.builtin().isWrapper(id) ? id : null;
    }

    private static void putOwner(JsonObject out, String key, String cls, Map<String, String> packages) {
        out.addProperty(key + "_class", cls);
        String id = packages.get(packageOf(cls));
        if (id != null && !ModResolver.builtin().isWrapper(id)) {
            out.addProperty(key, id);
        }
    }

    /** The Fabric module the first frame of the innermost exception is in, or null. */
    public static String insideLibrary(Stack stack) {
        Block b = stack.last();
        Frame f = b == null || b.frames().isEmpty() ? null : b.frames().get(0);
        return f != null && f.id() != null && !PLATFORM_IDS.contains(f.id()) && f.cls().startsWith("net.fabricmc.")
                ? f.id() : null;
    }

    /**
     * The class of the first frame of the innermost exception that is not the game, the JDK or a framework, when that
     * frame has no TRANSFORMER id (a plain or a knot// frame). Null otherwise: no later frame and no outer exception is
     * asked. It is no owner by itself. Only a jar class index that holds the class in exactly one mod makes it one.
     */
    public static String firstClass(Stack stack) {
        if (stack.last() != null) {
            for (Frame f : stack.last().frames()) {
                if (!FramePackages.isFramework(f.cls())) {
                    return f.id() == null ? f.cls() : null;
                }
            }
        }
        return null;
    }

    private static final Pattern MIXIN_HEAD = Pattern.compile("^(?:org[.]spongepowered[.]asm[.]|com[.]llamalad7[.]mixinextras[.])");

    /** The heads of the exceptions below the first one that Mixin itself threw, outermost first. */
    public static List<String> mixinHeads(Stack stack) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i < stack.blocks().size(); i++) {
            if (MIXIN_HEAD.matcher(stack.blocks().get(i).head()).find()) {
                out.add(stack.blocks().get(i).head());
            }
        }
        return out;
    }

    /** True when Mixin itself threw the innermost exception. */
    public static boolean thrownByMixin(Stack stack) {
        return stack.last() != null && MIXIN_HEAD.matcher(stack.last().head()).find();
    }

    private static final Pattern BUS = Pattern.compile("^(?:net\\.neoforged\\.bus\\.|net\\.minecraftforge\\.eventbus\\."
            + "|net\\.(?:neoforged|minecraftforge)\\.fml\\.(?:\\w+\\.)*\\w*ModContainer\\b)");

    /** A mod that gives the bus its listeners is at work itself: the bus refuses the listener. */
    private static final Pattern REGISTERS = Pattern.compile("^(?:register\\w*|addListener\\w*)$");
    /** The loader's own layers hold libraries. A server plugin or a masked mod never stands there. */
    private static final Pattern LIBRARY_LAYER = Pattern.compile("^(?:LAYER [A-Z]+|MC-BOOTSTRAP)/");
    private static final Pattern BY_NAME = Pattern.compile("^forName0?$");

    /**
     * True when the first mod frame only called the code that threw: the event bus, a class asked for by its name
     * (Class.forName), or a mixin handler of another mod, stands above it. Such a frame says who sent the event, not whose code failed. The innermost block with a mod frame
     * decides.
     */
    public static boolean ownerOnlyCalls(Stack stack) {
        boolean through = false;
        boolean named = stack.blocks().stream().anyMatch(b -> !owners(b.frames()).isEmpty());
        for (int i = stack.blocks().size() - 1; i >= 0; i--) {
            List<String> ids = owners(stack.blocks().get(i).frames());
            String owner = ids.isEmpty() ? null : ids.get(0);
            for (Frame f : stack.blocks().get(i).frames()) {
                if (named ? owner != null && owner.equals(frameOwner(f)) : f.id() == null && !FramePackages.isFramework(f.cls())) {
                    return through;
                }
                String hooked = handlerId(f);
                if (BUS.matcher(f.cls()).find() || StackOwnership.isReflectionLookupFrame(f)
                        || hooked != null && !hooked.equals(owner)) {
                    through = true;
                }
            }
        }
        return through;
    }

    private static final Pattern CLIENT_CLASS_HEAD = Pattern.compile(
            "^\\S*(?:RuntimeException|NoClassDefFoundError|ClassNotFoundException|IllegalAccessError)\\b");

    /**
     * True when a client class was refused or missing and the first mod frame only called the code that asked for it. The
     * text then proves no mod, so none is named.
     */
    public static boolean clientClassOfAnother(Stack stack) {
        return stack.blocks().stream().anyMatch(b -> CLIENT_CLASS_HEAD.matcher(b.head()).find()
                && dev.mcstatus.watchtower.core.analyze.CrashClassifier.namesClientClass(b.head())) && ownerOnlyCalls(stack);
    }

    /** True when a disk, network or memory error is in the stack. A stack overflow is none of them. */
    public static boolean hostError(Stack stack) {
        return hostHead(stack) != null;
    }

    /** The innermost disk, network or memory error of the stack, or null. */
    public static String hostHead(Stack stack) {
        for (int i = stack.blocks().size() - 1; i >= 0; i--) {
            if (HOST_ERROR.matcher(stack.blocks().get(i).head()).find()) {
                return stack.blocks().get(i).head();
            }
        }
        return null;
    }

    /** True when a text that lost its line ends holds such an error. */
    static boolean hostText(String text) {
        return HOST_ERROR.matcher(text).find();
    }

    private static final Pattern MORE = Pattern.compile("^\\s*\\.\\.\\. \\d+ (?:more|common)");
    private static final Pattern THREAD_END = Pattern.compile("^java\\.lang\\.(?:Thread|VirtualThread)$");

    /** True when the last line of the stack ends it: "... 12 more" or the frame of the thread itself. */
    public static boolean stackEnds(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (MORE.matcher(cut(lines.get(i))).find()) {
                return true;
            }
            Frame f = frameOfLine(lines.get(i));
            if (f != null) {
                return THREAD_END.matcher(f.cls()).find();
            }
        }
        return false;
    }

    /**
     * The mod of a caught error, or null when none is proven, its {@link #errorKey}, its innermost exception as one line, and
     * the exception a crash row of the same error shows: the first cause, or the thrown one when it has no cause.
     */
    public record Caught(String id, String key, String head, String shown) {
    }

    /**
     * The mod of an error the server caught and logged, or null when nothing is to be said (no mod is in the stack, or a disk,
     * network or memory error). It is the thrown owner, and none when the text was cut: more lines than are read, or the log
     * ends inside the stack.
     */
    public static Caught caughtOwner(List<String> lines, boolean cut) {
        return caughtOwner(lines, cut, null);
    }

    /** Same, with the mod ids of the server when they are known (null or empty: they are not). */
    public static Caught caughtOwner(List<String> lines, boolean cut, Set<String> installed) {
        Stack stack = read(lines);
        if (hostError(stack) || !hasModCode(stack, installed)) {
            return null;
        }
        boolean shortText = lines.size() >= MAX_LINES || cut && !stackEnds(lines);
        String id = null;
        if (!shortText) {
            Owner owner = thrownOwner(stack, installed, false);
            id = owner.id();
            boolean foreignDetector = stack.blocks().stream()
                    .anyMatch(b -> StackOwnership.hasForeignThreadDetector(b.head(), b.frames()));
            if (id == null && !foreignDetector && !thrownByMixin(stack) && !isStackOverflow(stack)
                    && !castUnclear(stack, installed, explicitIds(stack))) {
                Owner mixin = StackOwnership.resolveTopMixinOwnership(stack.blocks(), installed);
                if (mixin.id() != null) {
                    id = mixin.id();
                }
            }
        }
        String shown = stack.blocks().get(Math.min(1, stack.blocks().size() - 1)).head();
        return new Caught(id, errorKey(stack), plainHead(stack.last().head()), plainHead(shown));
    }

    /**
     * The key that tells the same error in two records: the innermost exception as one line and the first frame of a mod, the
     * innermost block first.
     */
    public static String errorKey(Stack stack) {
        String head = stack.blocks().isEmpty() ? "" : plainHead(stack.last().head());
        for (int i = stack.blocks().size() - 1; i >= 0; i--) {
            for (Frame f : stack.blocks().get(i).frames()) {
                if (frameOwner(f) != null || handlerId(f) != null) {
                    return head + "\n" + f.cls() + "." + f.method();
                }
            }
        }
        return head + "\n";
    }

    /** Log4j writes an exception with no message as "X: null", the JVM writes "X". */
    public static String plainHead(String head) {
        String s = head.endsWith(": null") ? head.substring(0, head.length() - ": null".length()) : head;
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    /** What the frames above have said so far: a call by name, the event bus, handlers that cannot be proven, the ids handlers spell. */
    private static final class Seen {
        boolean called;
        boolean bus;
        final Set<String> hooked = new HashSet<>();
        final Set<String> explicit;

        Seen(Set<String> explicit) {
            this.explicit = explicit;
        }

        /** The mod, unless it only called the code above, or the handler of another mod stands there. */
        Owner provenUnless(String id) {
            return called || bus || hooked.stream().anyMatch(x -> !x.equals(id)) ? Owner.UNCLEAR : new Owner(id, false);
        }
    }

    /** The same with no mod list and no stall. */
    public static Owner thrownOwner(Stack stack) {
        return thrownOwner(stack, null, false);
    }

    /**
     * The one decision who owns a thrown stack, for a crash report, a log row and a caught error alike. Unclear means mod
     * code is in the way and none is proven, so no later reader may pick one. No mod is named for a disk, network or memory
     * error, for an error Mixin itself threw, or when a stranger (a plugin, a driver, a masked id) stands above the first mod
     * frame. installed: the mod ids of the server when they are known; they check the id in a handler or method name.
     * watchdog: a stall is not pinned on a mod by a handler name.
     */
    public static Owner thrownOwner(Stack stack, Set<String> installed, boolean watchdog) {
        if (stack.blocks().isEmpty()) {
            return Owner.NONE;
        }
        if (isStackOverflow(stack)) {
            return overflowOwner(stack, installed);
        }
        boolean mod = hasModCode(stack, installed);
        if (hostError(stack)) {
            return mod || firstClass(stack) != null ? Owner.UNCLEAR : Owner.NONE;
        }
        Set<String> explicit = explicitIds(stack);
        if (castUnclear(stack, installed, explicit)) {
            return Owner.UNCLEAR;
        }
        if (!mod) {
            boolean unknown = stack.blocks().stream().flatMap(b -> b.frames().stream()).anyMatch(f -> addedByUnknown(f, installed));
            return unknown || StackOwnership.hasReflectionCaller(stack) ? Owner.UNCLEAR : Owner.NONE;
        }
        Seen seen = new Seen(explicit);
        for (int i = stack.blocks().size() - 1; i >= 0; i--) {
            Block block = stack.blocks().get(i);
            if (StackOwnership.hasForeignThreadDetector(block.head(), block.frames())) {
                return Owner.UNCLEAR;
            }
            String configOwner = StackOwnership.resolveModConfigSpecOwner(block.frames(), installed, explicit);
            if (configOwner != null) {
                return new Owner(configOwner, false);
            }
            // A handler of an outer exception only called the code that threw.
            Owner o = framesOwner(block.frames(), installed, !watchdog && i == stack.blocks().size() - 1, seen);
            if (o == null) {
                continue;
            }
            // Mixin itself threw: the frames only asked for the class, so a mod stands only when Mixin names its config too.
            return o.id() != null && thrownByMixin(stack)
                    && stack.blocks().stream().noneMatch(b -> b.head().contains(o.id() + ".mixins.json")) ? Owner.UNCLEAR : o;
        }
        return seen.hooked.isEmpty() ? Owner.NONE : Owner.UNCLEAR;
    }

    static Set<String> explicitIdsFromBlocks(List<Block> blocks) {
        Set<String> out = new HashSet<>();
        blocks.forEach(b -> out.addAll(explicitIds(b.frames())));
        return out;
    }

    private static Set<String> explicitIds(Stack stack) {
        return explicitIdsFromBlocks(stack.blocks());
    }

    /** The ids the handler names of some frames spell out. */
    static Set<String> explicitIds(List<Frame> frames) {
        Set<String> out = new HashSet<>();
        for (Frame f : frames) {
            String id = handlerId(f);
            if (id != null) {
                out.add(id);
            }
        }
        return out;
    }

    /** True when a frame carries the id of a mod, in its prefix, or in the name of a handler or of a method a mixin added. */
    private static boolean hasModCode(Stack stack, Set<String> installed) {
        Set<String> explicit = explicitIds(stack);
        return stack.blocks().stream().anyMatch(b -> b.frames().stream()
                .anyMatch(f -> !StackOwnership.isRegistryDataLoaderMixin(f, b.frames())
                        && (frameOwner(f) != null || handlerId(f) != null || addedOwner(f, installed, explicit) != null)));
    }

    /** {@link #framesOwner(List, Set, boolean, Seen)} for frames that stand alone. */
    static Owner framesOwner(List<Frame> frames, Set<String> installed, boolean handlers) {
        return framesOwner(frames, installed, handlers, new Seen(explicitIds(frames)));
    }

    /**
     * The owner some frames prove, top first, or null when no frame of them says anything. The first of these decides: a
     * frame of a mod, a mixin handler (the mod in its name, when at most four frames of the game it called are above it, and
     * the top frame itself when it wraps other code), a method a mixin added, and a stranger (which proves no
     * mod). A mod that only called the code above it (an event, a class asked for by name) is not proven either. handlers:
     * whether a name in a method may prove a mod here.
     */
    private static Owner framesOwner(List<Frame> frames, Set<String> installed, boolean handlers, Seen seen) {
        Set<String> known = installed == null || installed.isEmpty() ? null : installed;
        int helpers = 0;
        boolean onlyGame = true;
        for (int i = 0; i < frames.size(); i++) {
            Frame f = frames.get(i);
            if (StackOwnership.isRegistryDataLoaderMixin(f, frames)) {
                continue;
            }
            boolean own = handlers && onlyGame && helpers <= MAX_HELPERS;
            if (f.handler() != null) {
                String id = handlerId(f);
                if (id == null) {
                    continue;
                }
                if (known != null && !known.contains(id)) {
                    return Owner.UNCLEAR;
                }
                if (own && !(i > 0 && WRAPPING.contains(f.injector()))) {
                    return seen.provenUnless(id);
                }
                seen.hooked.add(id);
                continue;
            }
            if (JDK.matcher(f.cls()).find()) {
                if (StackOwnership.isReflectionLookupFrame(f)) {
                    seen.called = true;
                }
                continue;
            }
            if (isSameClassMixinHelper(f, i, frames, known)) {
                continue;
            }
            // One rule for a method a mixin added, wherever it stands: the mod in its own name, or none.
            String put = addedOwner(f, known, seen.explicit);
            if (put != null) {
                return own ? seen.provenUnless(put) : Owner.UNCLEAR;
            }
            if (addedByUnknown(f, known)) {
                return Owner.UNCLEAR;
            }
            String id = frameOwner(f);
            if (id != null) {
                return seen.provenUnless(id);
            }
            if (f.id() == null && !FramePackages.isFramework(f.cls()) && !LIBRARY_LAYER.matcher(f.place()).find()) {
                return Owner.UNCLEAR;
            }
            if (BUS.matcher(f.cls()).find()) {
                seen.bus = !REGISTERS.matcher(f.method()).find();
            }
            helpers++;
            onlyGame &= inGame(f);
        }
        return null;
    }
}
