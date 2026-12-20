/**
 * Port of CrashStack.java. Reads the thrown stack of a crash report or of one log entry: the exception, its "Caused by"
 * blocks and their frames. The innermost block is the code that threw. Nothing here names a mod by a word of a package:
 * an owner is the id of a TRANSFORMER/id@version frame, or the id a mixin handler name carries. A frame with no id names
 * none here: that needs the jar class index of the server (LL4 task 10 round 4).
 */
import { namesClientClass } from './crashClassifier.js';
import { classPart, isFramework } from './framePackages.js';
import { isFrameLibrary, isHandlerSkipped, isWrapper } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

export const THREAD_DETECTOR_LIST = 'list.mods.thread_detector';
let threadDetectors = [];

/** Points crashStack at the thread-detector list of the rulebook this run uses. Twin of RulebookHolder lookup. */
export function useThreadDetectors(lists) {
  const items = lists && Array.isArray(lists[THREAD_DETECTOR_LIST]) ? lists[THREAD_DETECTOR_LIST] : [];
  threadDetectors = items.filter((x) => typeof x === 'string' && x.trim() !== '').map((x) => x.trim());
}

try {
  const builtin = await loadBuiltinBundle();
  useThreadDetectors(builtin && builtin.lists ? builtin.lists : null);
} catch {
  // No bundle next to the page: no thread detectors loaded until useThreadDetectors is called.
}

const PLATFORM_IDS = new Set(['minecraft', 'neoforge', 'forge', 'fabricloader', 'java', 'mc-bootstrap']);
const MAX_LINE = 2000;
// The most lines of one stack that are read. A stack that goes on after them names no mod.
export const MAX_LINES = 5000;
// Every line end Java's \R knows, so a file with bare CR line ends reads the same in both.
export const LINE_END = /\r\n|[\n\r\v\f\u0085\u2028\u2029]/;
const FRAME = /^[ \t]*at\s+((?:[A-Z]+(?: [A-Z]+)*\/)?[^\s(]+)\(/;
const THREAD_HEAD = /^\s*(?:Threads:\s*)?(?:"([^"]+)"[^\n]*(?:\bId=\d|\bprio=\d|\btid=0x|\bnid=|\s#\d)|#\d+\s+"([^"]+)")/;
const TRANSFORMER = /^TRANSFORMER\/([a-z][\w-]*)@[^/\s]+\//i;
const HEAD = /^(?:[A-Za-z_$][\w$]{0,99}\.){1,20}[A-Za-z_$][\w$]{0,99}(?:Exception|Error|Throwable)\b/;
const HANDLER = /(?<![A-Za-z])([A-Za-z]{1,40})\$[a-z]{2,4}\d{3}\$([a-z][a-z0-9_]{0,63})\$/;
// These injectors run the code of the game or of another mod inside the handler, so only the top frame is the mod's own.
const WRAPPING = new Set(['redirect', 'wrapoperation', 'wrapmethod', 'wrapwithcondition']);
// An exception of Java's own file, network, database or archive code, at the start of a head or after the one that wraps it.
// A class that is only a word of the message (Cannot invoke "java.io.File.exists()") is none.
const HOST_ERROR = /(?:^|[\s:])java\.(?:(?:io|nio|net|sql|util\.zip)\.(?:\w+\.){0,4}\w+(?:Exception|Error)|util\.concurrent\.TimeoutException)\b|OutOfMemoryError/;
const CLASS_NAME = /^[A-Za-z_$][\w$]{0,99}(?:\.[A-Za-z_$][\w$]{0,99}){1,20}$/;
const JDK = /^(?:java|javax|jdk|sun)\./;
const COMPILER_METHOD = /^(?:lambda|access)\$/;
const MAX_HELPERS = 4;
const NONE = { id: null, unclear: false };
const UNCLEAR = { id: null, unclear: true };

/**
 * The thread name of a line that opens a thread in a dump, or null. Three forms: the one of the game's watchdog
 * ("Server thread" prio=8 Id=42 WAITING), of jstack ("Server thread" #31 prio=5 tid=0x2 waiting) and of a jcmd dump file
 * (#31 "Server thread").
 */
export function threadOfLine(line) {
  const m = THREAD_HEAD.exec(String(line ?? '').slice(0, MAX_LINE));
  return m ? m[1] ?? m[2] : null;
}

/** One frame: the place as written, its class and method, the id of its TRANSFORMER prefix, and its mixin handler. */
function frameOf(place) {
  const path = classPart(place);
  const dot = path.lastIndexOf('.');
  const method = dot > 0 ? path.slice(dot + 1) : '';
  const t = TRANSFORMER.exec(place);
  const h = HANDLER.exec(method);
  return {
    place,
    cls: dot > 0 ? path.slice(0, dot) : path,
    method,
    id: t ? t[1].toLowerCase() : null,
    handler: h ? h[2] : null,
    injector: h ? h[1].toLowerCase() : null,
  };
}

/** The frame of a place as a stack writes it. */
export const placeFrame = (place) => frameOf(place);

/** The frame a line of a stack holds, or null. */
export function frameOfLine(line) {
  const m = FRAME.exec(String(line ?? '').slice(0, MAX_LINE));
  return m && m[1].indexOf('.') > 0 ? frameOf(m[1]) : null;
}

/**
 * The blocks of the first stack in the lines: {head, frames}. A "Caused by:" line starts a block. The frames of suppressed
 * stacks are kept apart, in the suppressed list of the result.
 */
export function blocks(lines) {
  const out = [];
  out.suppressed = [];
  let suppressed = false;
  let open = null;
  for (let i = 0; i < lines.length && i < MAX_LINES; i++) {
    const line = String(lines[i] ?? '').slice(0, MAX_LINE);
    if (line.startsWith('-- ') || line.startsWith('A detailed walkthrough')) break;
    if (line.startsWith('Caused by:')) {
      open = { head: line.slice('Caused by:'.length).trim(), frames: [] };
      out.push(open);
      suppressed = false;
      continue;
    }
    const text = line.trim();
    if (!open && HEAD.test(text)) {
      open = { head: text, frames: [] };
      out.push(open);
      continue;
    }
    if (text.startsWith('Suppressed:')) { suppressed = true; continue; }
    const f = frameOfLine(line);
    if (!f) continue;
    if (suppressed) {
      out.suppressed.push(f);
      continue;
    }
    if (!open) { open = { head: '', frames: [] }; out.push(open); }
    open.frames.push(f);
  }
  return out;
}

/** The lines of a report from its Description on, where the thrown stack stands. A text with no Description is read whole. */
export function reportLines(text) {
  const lines = String(text ?? '').split(LINE_END);
  const at = lines.findIndex((l) => l.startsWith('Description:'));
  return at < 0 ? lines : lines.slice(at + 1);
}

/** True for the game, the loader, a wrapper and a frame library: such an id is never the owner of a crash. */
export function notAnOwner(id) {
  return id == null || PLATFORM_IDS.has(id) || isWrapper(id) || isFrameLibrary(id);
}

/** The mod a frame belongs to by its TRANSFORMER prefix, or null. */
export function frameOwner(f) {
  // A handler in a class of another mod is the code of the mod in its name, not of the class.
  return notAnOwner(f.id) || isFramework(f.cls) || (f.handler && f.handler !== f.id) ? null : f.id;
}

/** The mods of one block, in stack order, each once. */
export function owners(block) {
  const out = [];
  for (const f of block.frames) {
    const id = frameOwner(f);
    if (id && !out.includes(id)) out.push(id);
  }
  return out;
}

/** The word before the first $ of a method that is not the compiler's: a mixin names its methods so (alphamod$tick). */
function addedWord(f) {
  const at = f.handler || COMPILER_METHOD.test(f.method) || f.method.startsWith('mixinextras$') ? -1 : f.method.indexOf('$');
  return at < 0 ? null : f.method.slice(0, at);
}

const KOTLIN_METHOD = /\$(?:default|lambda|suspendImpl|\d)/;

function inGame(f) {
  return f.cls.startsWith('net.minecraft.');
}

/**
 * The mod that put a method into a class of the game, the loader or another mod, by the word before its $. The word is free,
 * so it counts only when it is the id of an installed mod, or a handler of the same stack spells it. A frame with no id and
 * a method of the Kotlin compiler (create$default) say nothing.
 */
function addedOwner(f, installed, explicit) {
  const word = addedWord(f);
  return word && word !== f.id && (f.id || inGame(f)) && (installed?.has(word) || explicit.has(word))
    && (inGame(f) || !KOTLIN_METHOD.test(f.method)) && !notAnOwner(word) ? word : null;
}

/** True when a mixin nobody can be told put the method there, so no mod is proven by the frame or by one below it. */
function addedByUnknown(f, installed) {
  return inGame(f) ? addedWord(f) != null : frameOwner(f) != null && addedByOther(f, installed);
}

/** True when a mixin of another mod, or one that cannot be told, put this method into a class of the frame's mod. */
function addedByOther(f, installed) {
  const word = addedWord(f);
  if (!word || word === f.id || !/^[a-z][a-z0-9_]{1,63}$/.test(word)) return false;
  return installed && installed.size ? installed.has(word) : !KOTLIN_METHOD.test(f.method);
}

function handlerId(f) {
  return f.handler && !notAnOwner(f.handler) && !isHandlerSkipped(f.handler) ? f.handler : null;
}

/** True when the innermost exception is a StackOverflowError. */
export function isStackOverflow(list) {
  return list.length > 0 && /\bStackOverflowError\b/.test(list[list.length - 1].head);
}

/**
 * A stack overflow names a mod only when a place of that mod repeats as the loop does: at least twice, and at least half as
 * often as the place that repeats most: {id, unclear}. A frame seen once says who was called, not who called itself without
 * end. No other mod may have a place in the loop, counted from a tenth of that number. A handler that wraps a call of the
 * game stays on the stack for a loop of the game, so it and the code it ran are no proof.
 */
function overflowOwner(list, installed) {
  const frames = list[list.length - 1].frames;
  const cycle = detectOverflowCycleMods(frames, installed, explicitIds(list));
  return cycle.length === 1 ? { id: cycle[0], unclear: false } : { id: null, unclear: true };
}

/** The handlers that wrap a call, and the frames of the same mod (with what runs between them) above each. */
function wrappedFrames(frames) {
  const out = new Set();
  frames.forEach((f, i) => {
    if (!f.handler || !WRAPPING.has(f.injector)) return;
    out.add(i);
    for (let j = i - 1; j >= 0; j--) {
      const up = frames[j];
      if (!(up.id === f.handler && !up.handler) && !JDK.test(up.cls) && !up.cls.startsWith('com.llamalad7.')) break;
      out.add(j);
    }
  });
  return out;
}

/**
 * The loader hangs the failures of its worker threads on one exception as suppressed stacks. Only then is a suppressed stack
 * the failure, and one mod in all of them is named: {id, unclear}. Any other suppressed stack came after the failure.
 */
export function suppressedOwner(list, installed = null) {
  const b = list[list.length - 1];
  const joined = b && (/\b(?:CompletionException|ExecutionException|ModLoading\w*)/.test(b.head)
    || (b.frames.length && b.frames[0].cls.startsWith('net.neoforged.fml.DeferredWorkQueue')));
  const ids = joined ? owners({ frames: list.suppressed }) : [];
  if (!ids.length) return NONE;
  // The same guards as any other stack: one mod, and nothing of another above it.
  const o = ids.length === 1 && !hostError(list) ? framesOwner(list.suppressed, installed) : null;
  return o && o.id === ids[0] ? o : UNCLEAR;
}

/** A class cast with two or more mods below a top frame that is no mod's proves neither of them. */
function castUnclear(list, installed, explicit) {
  if (!list.length) return false;
  const b = list[list.length - 1];
  if (!/\bClassCastException\b/.test(b.head) || !b.frames.length) return false;
  return owners(b).length > 1 && frameOwner(b.frames[0]) == null && addedOwner(b.frames[0], installed, explicit) == null;
}

/** package to the one mod whose TRANSFORMER frame is in exactly that package. A package seen under two ids maps to null. */
function packageOwners(text) {
  const out = new Map();
  for (const line of String(text ?? '').split(LINE_END)) {
    const f = frameOfLine(line);
    if (!f || !f.id || PLATFORM_IDS.has(f.id)) continue;
    const pkg = packageOf(f.cls);
    out.set(pkg, out.has(pkg) && out.get(pkg) !== f.id ? null : f.id);
  }
  return out;
}

function packageOf(cls) {
  const dot = cls.lastIndexOf('.');
  return dot < 0 ? '' : cls.slice(0, dot);
}

function className(word) {
  const w = String(word ?? '').replace(/^['"]/, '').replace(/['".,]{1,3}$/, '');
  return CLASS_NAME.test(w) ? w : null;
}

/** The class name after a marker, or null. */
function classAfter(text, marker) {
  const at = text.indexOf(marker);
  if (at < 0) return null;
  const rest = text.slice(at + marker.length).trim();
  const end = rest.indexOf(' ');
  return className(end < 0 ? rest : rest.slice(0, end));
}

/** True when two classes share their first two package words, so both may be parts of one mod. */
function sameVendor(a, b) {
  return a.split('.').slice(0, 2).join('.') === b.split('.').slice(0, 2).join('.');
}

/**
 * A missing method at the top of the innermost exception, or null. NoSuchMethodError: the caller (owner of the frame that
 * made the call) and the class that lacks the method. AbstractMethodError: the class that lacks the method and the
 * interface it was asked through. An owner is proven by a TRANSFORMER frame in exactly the same package.
 */
export function linkError(list, text, installed) {
  if (!list.length) return null;
  const b = list[list.length - 1];
  const head = b.head;
  const kind = head.startsWith('java.lang.NoSuchMethodError') ? 'no_such_method'
    : head.startsWith('java.lang.AbstractMethodError') ? 'abstract_method' : null;
  if (!kind) return null;
  const pkgs = packageOwners(text);
  const ownerOf = (cls) => {
    const id = pkgs.get(packageOf(cls)) ?? null;
    return id != null && !isWrapper(id) ? id : null;
  };
  const out = { kind };
  const top = b.frames.length ? b.frames[0] : null;
  if (kind === 'no_such_method') {
    if (top) {
      const hooked = handlerId(top);
      const put = addedOwner(top, installed, explicitIds(list));
      const id = put || addedByUnknown(top, installed) ? put
        : top.handler ? (hooked && (!installed || !installed.size || installed.has(hooked)) ? hooked : null) : top.id;
      if (id && !PLATFORM_IDS.has(id) && !isWrapper(id)) out.caller = id;
    }
    const colon = head.indexOf(':');
    const paren = head.indexOf('(');
    const before = colon < 0 || paren < colon ? '' : head.slice(colon + 1, paren).trim();
    const word = before.slice(before.lastIndexOf(' ') + 1);
    const dot = word.lastIndexOf('.');
    const cls = dot > 0 ? className(word.slice(0, dot)) : null;
    // A class with the caller's own first two package words may be the caller's own, so nothing is said about it.
    if (cls && top && !isFramework(cls) && !sameVendor(cls, top.cls)) {
      out.target_class = cls;
      const owner = ownerOf(cls);
      if (owner) out.target = owner;
    }
    return out;
  }
  const impl = resolveAbstractMethodReceiverClass(head);
  const api = classAfter(head, ' of interface ') || classAfter(head, ' of abstract class ') || classAfter(head, ' of class ');
  if (impl && !isFramework(impl)) {
    out.receiver_class = impl;
    const owner = ownerOf(impl) || resolveSharedSubpackageOwner(impl, pkgs);
    if (owner) out.receiver = owner;
  }
  if (api && impl && !isFramework(api) && !sameVendor(impl, api)) {
    out.target_class = api;
    const owner = ownerOf(api);
    if (owner) out.target = owner;
  }
  if (!out.receiver && !out.target && top && impl && api
      && !isFramework(impl) && !isFramework(api)
      && sameRootModPackage(impl, api)) {
    const hooked = handlerId(top);
    const put = addedOwner(top, installed, explicitIds(list));
    const callerId = put || addedByUnknown(top, installed) ? put
      : top.handler ? (hooked && (!installed || !installed.size || installed.has(hooked)) ? hooked : null) : top.id;
    if (callerId && !PLATFORM_IDS.has(callerId) && !isWrapper(callerId)) out.caller = callerId;
  }
  return out;
}

/** The Fabric module the first frame of the innermost exception is in, or null. */
export function insideLibrary(list) {
  const f = list.length ? list[list.length - 1].frames[0] : null;
  return f && f.id && !PLATFORM_IDS.has(f.id) && f.cls.startsWith('net.fabricmc.') ? f.id : null;
}

/**
 * The class of the first frame of the innermost exception that is not the game, the JDK or a framework, when that frame has
 * no TRANSFORMER id (a plain or a knot// frame), else null. It is no owner: the Java side asks the jar class index.
 */
export function firstClass(list) {
  if (!list.length) return null;
  const f = list[list.length - 1].frames.find((x) => !isFramework(x.cls));
  return f && !f.id ? f.cls : null;
}

const MIXIN_HEAD = /^(?:org\.spongepowered\.asm\.|com\.llamalad7\.mixinextras\.)/;

/** The heads of the exceptions below the first one that Mixin itself threw, outermost first. */
export function mixinHeads(list) {
  return list.slice(1).map((b) => b.head).filter((h) => MIXIN_HEAD.test(h));
}

/** True when Mixin itself threw the innermost exception. */
export function thrownByMixin(list) {
  return list.length > 0 && MIXIN_HEAD.test(list[list.length - 1].head);
}

const BUS = /^(?:net\.neoforged\.bus\.|net\.minecraftforge\.eventbus\.|net\.(?:neoforged|minecraftforge)\.fml\.(?:\w+\.)*\w*ModContainer\b)/;
// A mod that gives the bus its listeners is at work itself: the bus refuses the listener.
const REGISTERS = /^(?:register\w*|addListener\w*)$/;
// The loader's own layers hold libraries. A server plugin or a masked mod never stands there.
const LIBRARY_LAYER = /^(?:LAYER [A-Z]+|MC-BOOTSTRAP)\//;
const BY_NAME = /^forName0?$/;

const REGISTRY_DATA_LOADER = 'net.minecraft.resources.RegistryDataLoader';
const METHOD_HANDLES_LOOKUP = 'java.lang.invoke.MethodHandles$Lookup';

/**
 * True for reflection and dynamic lookup frames whose calling mod only probed for a class, method, field,
 * constructor, or annotation, rather than owning the failing target. Twin of StackOwnership.isReflectionLookupFrame.
 */
export function isReflectionLookupFrame(frame) {
  if (!frame || !frame.cls) return false;
  const cls = frame.cls;
  const method = frame.method ?? '';
  if (cls === 'java.lang.Class') {
    return method.startsWith('getDeclaredMethod')
      || method.startsWith('getMethod')
      || method.startsWith('getDeclaredField')
      || method.startsWith('getField')
      || method.startsWith('getDeclaredConstructor')
      || method.startsWith('getConstructor')
      || method.startsWith('getAnnotation')
      || method.startsWith('getDeclaredAnnotation')
      || method === 'forName'
      || method === 'forName0';
  }
  if (cls.startsWith('java.lang.reflect.')) return true;
  if (cls === METHOD_HANDLES_LOOKUP) {
    return method === 'findClass'
      || method === 'accessClass'
      || method.startsWith('findStatic')
      || method.startsWith('findVirtual')
      || method.startsWith('findSpecial')
      || method.startsWith('findConstructor')
      || method.startsWith('findGetter')
      || method.startsWith('findSetter')
      || method.startsWith('findVarHandle')
      || method.startsWith('unreflect')
      || method.startsWith('resolve');
  }
  return false;
}

function isRegistryDataLoaderLoad(frame) {
  return frame != null && frame.cls === REGISTRY_DATA_LOADER && frame.method === 'load';
}

function isAdjacentToRegistryDataLoaderLoad(context, index) {
  return (index + 1 < context.length && isRegistryDataLoaderLoad(context[index + 1]))
    || (index - 1 >= 0 && isRegistryDataLoaderLoad(context[index - 1]));
}

/**
 * True when frame is a Mixin handler or RegistryDataLoaderMixin frame immediately adjacent to
 * net.minecraft.resources.RegistryDataLoader.load in the same stack block. Twin of StackOwnership.isRegistryDataLoaderMixin.
 */
export function isRegistryDataLoaderMixin(frame, context) {
  if (!frame || !Array.isArray(context) || !context.length) return false;
  const isHandler = Boolean(frame.handler);
  const isMixinClass = Boolean(frame.cls && frame.cls.endsWith('RegistryDataLoaderMixin'));
  if (!isHandler && !isMixinClass) return false;
  for (let i = 0; i < context.length; i++) {
    const c = context[i];
    if (c !== frame && !(c && c.place === frame.place && c.cls === frame.cls && c.method === frame.method)) continue;
    if (isHandler && isAdjacentToRegistryDataLoaderLoad(context, i)) return true;
    if (isMixinClass && (isAdjacentToRegistryDataLoaderLoad(context, i)
      || (i + 1 < context.length && context[i + 1]?.handler && isAdjacentToRegistryDataLoaderLoad(context, i + 1)))) {
      return true;
    }
  }
  return false;
}

function isSameClassMixinHelper(f, index, frames, installed) {
  if (!f || f.handler || inGame(f) || addedWord(f) == null) return false;
  for (let j = index + 1; j < frames.length; j++) {
    const next = frames[j];
    if (JDK.test(next.cls)) continue;
    if (next.cls !== f.cls) return false;
    if (next.handler) {
      const id = handlerId(next);
      return Boolean(id && (!installed || !installed.size || installed.has(id)));
    }
    if (addedWord(next) == null) return false;
  }
  return false;
}

/**
 * Resolves Mixin handler ownership across exception blocks, inspecting inner Caused by: blocks first.
 * Twin of StackOwnership.resolveTopMixinOwnership.
 */
export function resolveTopMixinOwnership(list, installed = null) {
  if (!Array.isArray(list) || !list.length) return NONE;
  const known = installed && installed.size ? installed : null;
  const explicit = explicitIds(list);
  for (let b = list.length - 1; b >= 0; b--) {
    if (hasForeignThreadDetector(list[b].head, list[b].frames)) return UNCLEAR;
    const frames = list[b].frames;
    for (let i = 0; i < frames.length; i++) {
      const f = frames[i];
      if (isRegistryDataLoaderMixin(f, frames)) continue;
      if (isReflectionLookupFrame(f)) return UNCLEAR;
      if (JDK.test(f.cls)) continue;
      if (f.handler) {
        const id = handlerId(f);
        if (!id) continue;
        if (known && !known.has(id)) return UNCLEAR;
        return { id, unclear: false };
      }
      if (isSameClassMixinHelper(f, i, frames, known)) continue;
      if (addedByUnknown(f, known)) return UNCLEAR;
      if (addedOwner(f, known, explicit)) return NONE;
      if (frameOwner(f)) return NONE;
      if (BUS.test(f.cls) && !REGISTERS.test(f.method)) return UNCLEAR;
      if (!f.id && !isFramework(f.cls) && !LIBRARY_LAYER.test(f.place)) return UNCLEAR;
    }
  }
  return NONE;
}

function hasReflectionCaller(list) {
  if (!Array.isArray(list) || !list.length) return false;
  for (let b = list.length - 1; b >= 0; b--) {
    let sawReflection = false;
    for (const f of list[b].frames) {
      if (isReflectionLookupFrame(f)) {
        sawReflection = true;
        continue;
      }
      if (sawReflection && f.cls && !isFramework(f.cls)) return true;
    }
  }
  return false;
}

/**
 * True when the first mod frame only called the code that threw: the event bus, a reflection lookup frame,
 * or a mixin handler of another mod, stands above it. Such a frame says who sent the event, not whose code failed.
 * The innermost block with a mod frame decides.
 */
export function ownerOnlyCalls(list) {
  let through = false;
  const named = list.some((b) => owners(b).length > 0);
  for (let i = list.length - 1; i >= 0; i--) {
    const owner = owners(list[i])[0] ?? null;
    for (const f of list[i].frames) {
      if (named ? owner != null && frameOwner(f) === owner : !f.id && !isFramework(f.cls)) return through;
      const hooked = handlerId(f);
      if (BUS.test(f.cls) || isReflectionLookupFrame(f) || (hooked && hooked !== owner)) through = true;
    }
  }
  return through;
}

const CLIENT_CLASS_HEAD = /^\S*(?:RuntimeException|NoClassDefFoundError|ClassNotFoundException|IllegalAccessError)\b/;

/**
 * True when a client class was refused or missing and the first mod frame only called the code that asked for it. The text
 * then proves no mod, so none is named.
 */
export function clientClassOfAnother(list) {
  return list.some((b) => CLIENT_CLASS_HEAD.test(b.head) && namesClientClass(b.head)) && ownerOnlyCalls(list);
}

/** True when a disk, network or memory error is in the stack. A stack overflow is none of them. */
export function hostError(list) {
  return hostHead(list) != null;
}

/** The innermost disk, network or memory error of the stack, or null. */
export function hostHead(list) {
  return list.findLast((b) => HOST_ERROR.test(b.head))?.head ?? null;
}

const MORE = /^\s*\.\.\. \d+ (?:more|common)/;
const THREAD_END = /^java\.lang\.(?:Thread|VirtualThread)$/;

/** True when the last line of the stack ends it: "... 12 more" or the frame of the thread itself. */
export function stackEnds(lines) {
  for (let i = lines.length - 1; i >= 0; i--) {
    if (MORE.test(String(lines[i] ?? '').slice(0, MAX_LINE))) return true;
    const f = frameOfLine(lines[i]);
    if (f) return THREAD_END.test(f.cls);
  }
  return false;
}

/**
 * The mod of an error the server caught and logged: null when nothing is to be said (no mod is in the stack, or a disk,
 * network or memory error), else {id, key}. It is the thrown owner, and none when the text was cut: more lines than are read, or
 * the log ends inside the stack.
 */
export function caughtOwner(lines, cut, installed = null) {
  const list = blocks(lines);
  if (hostError(list) || !hasModCode(list, installed)) return null;
  const short = lines.length >= MAX_LINES || (cut && !stackEnds(lines));
  let id = null;
  if (!short) {
    id = thrownOwner(list, installed).id;
    const foreignDetector = list.some((b) => hasForeignThreadDetector(b.head, b.frames));
    if (!id && !foreignDetector && !thrownByMixin(list) && !isStackOverflow(list) && !castUnclear(list, installed, explicitIds(list))) {
      const mixin = resolveTopMixinOwnership(list, installed);
      if (mixin.id) id = mixin.id;
    }
  }
  return { id, key: errorKey(list) };
}

/**
 * The key that tells the same error in two records: the innermost exception as one line and the first frame of a mod, the
 * innermost block first. Log4j writes an exception with no message as "X: null", the JVM writes "X".
 */
export function errorKey(list) {
  for (let i = list.length - 1; i >= 0; i--) {
    const f = list[i].frames.find((x) => frameOwner(x) || handlerId(x));
    if (f) return `${plainHead(list[list.length - 1].head)}\n${f.cls}.${f.method}`;
  }
  return list.length ? `${plainHead(list[list.length - 1].head)}\n` : '\n';
}

export function plainHead(head) {
  return (head.endsWith(': null') ? head.slice(0, -': null'.length) : head).slice(0, 300);
}

/**
 * The one decision who owns a thrown stack, for a crash report, a log row and a caught error alike: {id, unclear}. unclear
 * means mod code is in the way and none is proven, so no later reader may pick one. No mod is named for a disk, network or
 * memory error, for an error Mixin itself threw, or when a stranger (a plugin, a driver, a masked id) stands above the first
 * mod frame. installed: the mod ids of the server when they are known; they check the id in a handler or method name.
 * watchdog: a stall is not pinned on a mod by a handler name.
 */
export function thrownOwner(list, installed = null, watchdog = false) {
  if (!list.length) return NONE;
  if (isStackOverflow(list)) return overflowOwner(list, installed);
  const mod = hasModCode(list, installed);
  if (hostError(list)) return mod || firstClass(list) != null ? UNCLEAR : NONE;
  const explicit = explicitIds(list);
  if (castUnclear(list, installed, explicit)) return UNCLEAR;
  if (!mod) {
    const unknown = list.some((b) => b.frames.some((f) => addedByUnknown(f, installed)));
    return unknown || hasReflectionCaller(list) ? UNCLEAR : NONE;
  }
  const seen = { called: false, bus: false, hooked: new Set(), explicit };
  for (let i = list.length - 1; i >= 0; i--) {
    const block = list[i];
    if (hasForeignThreadDetector(block.head, block.frames)) return UNCLEAR;
    const configOwner = resolveModConfigSpecOwner(block.frames, installed, explicit);
    if (configOwner) return { id: configOwner, unclear: false };
    // A handler of an outer exception only called the code that threw.
    const o = framesOwner(block.frames, installed, !watchdog && i === list.length - 1, seen);
    // Mixin itself threw: the frames only asked for the class, so a mod stands only when Mixin names its config too.
    if (o) return o.id && thrownByMixin(list) && !list.some((b) => b.head.includes(`${o.id}.mixins.json`)) ? UNCLEAR : o;
  }
  return seen.hooked.size ? UNCLEAR : NONE;
}

const GENERIC_PACKAGE_ROOTS = new Set([
  'com', 'org', 'net', 'io', 'dev', 'me', 'co', 'uk', 'de', 'fr', 'ru', 'cn', 'jp',
  'ca', 'au', 'nl', 'pl', 'se', 'br', 'in', 'gg', 'mc', 'xyz', 'info', 'biz', 'edu', 'gov',
]);
const TRANSFORMER_TOKEN = /TRANSFORMER\/([a-z][\w-]*)@[^/\s]+\//ig;
const CURRENT_THREAD = /\bcurrent\s*:\s*["']?([^"',;\)\]\r\n]+)/i;
const FOREIGN_THREAD_HINT = /\b(?:wrong thread|multiple threads|different thread|off[- ]thread)\b/i;
const WORKER_THREAD_CLASS = /(?:ForkJoinPool|ThreadPoolExecutor|CompletableFuture|Worker)/;

function resolveAbstractMethodReceiverClass(head) {
  if (!head) return null;
  const impl = classAfter(head, 'Receiver class ');
  if (impl) return impl;
  if (head.includes('AbstractMethodError') || head.includes('Missing implementation')) {
    return classAfter(head, ' of abstract class ') || classAfter(head, ' of class ');
  }
  return null;
}

function resolveSharedSubpackageOwner(cls, pkgs) {
  if (!cls || !pkgs || !pkgs.size) return null;
  const pkg = packageOf(cls);
  if (!pkg) return null;
  const parts = pkg.split('.');
  if (parts.length < 3) return null;
  const prefix3 = `${parts[0]}.${parts[1]}.${parts[2]}`;
  const ownersSet = new Set();
  for (const [p, id] of pkgs) {
    if (!id || notAnOwner(id)) continue;
    if (p === prefix3 || p.startsWith(`${prefix3}.`)) ownersSet.add(id);
  }
  return ownersSet.size === 1 ? [...ownersSet][0] : null;
}

export function sameRootModPackage(a, b) {
  if (!a || !b) return false;
  const pa = a.split('.');
  const pb = b.split('.');
  if (pa.length < 2 || pb.length < 2) return false;
  if (pa[0] === pb[0] && !GENERIC_PACKAGE_ROOTS.has(pa[0].toLowerCase())) return true;
  return pa.length >= 3 && pb.length >= 3 && pa[0] === pb[0] && pa[1] === pb[1] && pa[2] === pb[2];
}

/** Twin of StackOwnership.resolveLinkageTargetMod. */
export function resolveLinkageTargetMod(exceptionLine) {
  if (!exceptionLine || !String(exceptionLine).trim()) return null;
  const text = String(exceptionLine);
  const pkgs = packageOwners(text);
  const receiver = resolveAbstractMethodReceiverClass(text);
  if (receiver && !isFramework(receiver)) {
    const exact = pkgs.get(packageOf(receiver));
    if (exact && !notAnOwner(exact)) return exact;
    const sub = resolveSharedSubpackageOwner(receiver, pkgs);
    if (sub) return sub;
  }
  TRANSFORMER_TOKEN.lastIndex = 0;
  let m;
  while ((m = TRANSFORMER_TOKEN.exec(text)) !== null) {
    const id = m[1].toLowerCase();
    if (!notAnOwner(id)) return id;
  }
  return null;
}

/** Twin of StackOwnership.detectOverflowCycleMods. */
export function detectOverflowCycleMods(frames, installed = null, explicit = null) {
  if (!Array.isArray(frames) || !frames.length) return [];
  const exp = explicit ?? new Set(frames.map(handlerId).filter(Boolean));
  const wrapped = wrappedFrames(frames);
  const places = new Map();
  const ids = new Map();
  const own = new Set();
  let most = 0;
  frames.forEach((f, i) => {
    if (!f) return;
    const n = (places.get(f.place) || 0) + 1;
    places.set(f.place, n);
    most = Math.max(most, n);
    const named = handlerId(f) || addedOwner(f, installed, exp);
    const unknown = !named && addedByUnknown(f, installed);
    const id = named || (unknown ? '?' : frameOwner(f));
    if (id) {
      ids.set(f.place, id);
      if (!unknown && !wrapped.has(i)) own.add(f.place);
    }
  });
  const inLoop = new Set();
  const proven = new Set();
  for (const f of frames) {
    if (!f) continue;
    const id = ids.get(f.place);
    if (!id) continue;
    const n = places.get(f.place);
    if (n >= 2 && n * 10 >= most) {
      inLoop.add(id);
      if (n * 2 >= most && own.has(f.place)) proven.add(id);
    }
  }
  if (inLoop.has('?')) return [];
  if ((inLoop.size === 1 && proven.size === 1) || (inLoop.size === 2 && proven.size === 2)) return [...proven];
  return [];
}

function isModConfigSpecGet(f) {
  const cls = f?.cls;
  if (!cls) return false;
  return (cls.endsWith('ConfigSpec$ConfigValue')
    || cls === 'net.neoforged.neoforge.common.ModConfigSpec$ConfigValue'
    || cls === 'net.minecraftforge.common.ForgeConfigSpec$ConfigValue')
    && (f.method === 'get' || f.method === 'getRaw');
}

function isConfigPreambleFrame(f) {
  const cls = f.cls;
  return JDK.test(cls)
    || cls.startsWith('com.google.common.')
    || cls.endsWith('ConfigSpec$ConfigValue')
    || isFramework(cls);
}

/** Twin of StackOwnership.resolveModConfigSpecOwner. */
export function resolveModConfigSpecOwner(frames, installed = null, explicit = null) {
  if (!Array.isArray(frames) || !frames.length) return null;
  const known = installed && installed.size ? installed : null;
  const exp = explicit ?? new Set(frames.map(handlerId).filter(Boolean));
  let sawConfigSpec = false;
  for (const f of frames) {
    if (!f || !f.cls) continue;
    if (isModConfigSpecGet(f)) {
      sawConfigSpec = true;
      continue;
    }
    if (!sawConfigSpec) {
      if (isConfigPreambleFrame(f)) continue;
      return null;
    }
    if (isConfigPreambleFrame(f)) continue;
    if (f.handler) {
      const id = handlerId(f);
      return id && (!known || known.has(id)) ? id : null;
    }
    const added = addedOwner(f, known, exp);
    if (added) return added;
    if (addedByUnknown(f, known)) return null;
    const direct = frameOwner(f);
    if (direct) return direct;
    if (f.id) continue;
    return null;
  }
  return null;
}

/** Twin of StackOwnership.hasForeignThreadDetector. */
export function hasForeignThreadDetector(exceptionLine, frames) {
  if (!threadDetectors.length) return false;
  const line = exceptionLine == null ? null : String(exceptionLine);
  const matched = threadDetectors.some((token) =>
    (line != null && line.includes(token))
    || (Array.isArray(frames) && frames.some((f) => f && ((f.cls && f.cls.includes(token)) || (f.place && f.place.includes(token)))))
  );
  if (!matched) return false;
  if (line != null) {
    const m = CURRENT_THREAD.exec(line);
    if (m) {
      const low = m[1].trim().toLowerCase();
      return low !== 'server thread' && low !== 'main';
    }
    if (FOREIGN_THREAD_HINT.test(line)) return true;
  }
  if (Array.isArray(frames)) {
    for (const f of frames) {
      if (f && f.cls && WORKER_THREAD_CLASS.test(f.cls)) return true;
    }
  }
  return false;
}

/** The ids the handler names of a stack spell out. */
export function explicitIds(list) {
  return new Set(list.flatMap((b) => b.frames.map(handlerId)).filter(Boolean));
}

/** True when a frame carries the id of a mod, in its prefix, or in the name of a handler or of a method a mixin added. */
function hasModCode(list, installed) {
  const explicit = explicitIds(list);
  return list.some((b) => b.frames.some((f) => !isRegistryDataLoaderMixin(f, b.frames) && (frameOwner(f) || handlerId(f) || addedOwner(f, installed, explicit))));
}

/**
 * The owner some frames prove, top first, or null when no frame of them says anything. The first of these decides: a frame
 * of a mod, a mixin handler (the mod in its name, when at most four frames of the game it called are above it, and the top
 * frame itself when it wraps other code), a method a mixin added, and a stranger (which proves no mod). A mod
 * that only called the code above it (an event, a class asked for by name) is not proven either. handlers: whether a name
 * in a method may prove a mod here.
 */
export function framesOwner(frames, installed = null, handlers = true, seen = null) {
  const known = installed && installed.size ? installed : null;
  seen ??= { called: false, bus: false, hooked: new Set(), explicit: explicitIds([{ frames }]) };
  let helpers = 0;
  for (let i = 0; i < frames.length; i++) {
    const f = frames[i];
    if (isRegistryDataLoaderMixin(f, frames)) continue;
    const own = handlers && helpers <= MAX_HELPERS;
    if (f.handler) {
      const id = handlerId(f);
      if (!id) continue;
      if (known && !known.has(id)) return UNCLEAR;
      if (own && !(i > 0 && WRAPPING.has(f.injector))) return provenUnless(seen, id);
      seen.hooked.add(id);
      continue;
    }
    if (JDK.test(f.cls)) {
      if (isReflectionLookupFrame(f)) seen.called = true;
      continue;
    }
    if (isSameClassMixinHelper(f, i, frames, known)) continue;
    // One rule for a method a mixin added, wherever it stands: the mod in its own name, or none.
    const put = addedOwner(f, known, seen.explicit);
    if (put) return own ? provenUnless(seen, put) : UNCLEAR;
    if (addedByUnknown(f, known)) return UNCLEAR;
    const id = frameOwner(f);
    if (id) return provenUnless(seen, id);
    if (!f.id && !isFramework(f.cls) && !LIBRARY_LAYER.test(f.place)) return UNCLEAR;
    if (BUS.test(f.cls)) seen.bus = !REGISTERS.test(f.method);
    helpers = inGame(f) ? helpers + 1 : Infinity;
  }
  return null;
}

/** The mod, unless it only called the code above, or the handler of another mod stands there. */
function provenUnless(seen, id) {
  return seen.called || seen.bus || [...seen.hooked].some((x) => x !== id) ? UNCLEAR : { id, unclear: false };
}
