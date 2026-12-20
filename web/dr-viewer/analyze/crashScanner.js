/**
 * Port of CrashReportScanner + CrashDetails + CrashReportParser (subset).
 * 1.0.13: TRANSFORMER primary_mod_id (G-01), watchdog seconds→ms (G-03).
 */
import { classPart, isFramework } from './framePackages.js';
import { resolveFrame } from './modResolver.js';
import {
  LINE_END, MAX_LINES, blocks, clientClassOfAnother, explicitIds, firstClass, frameOfLine, framesOwner, hostError, insideLibrary, linkError, mixinHeads, placeFrame, reportLines,
  resolveModConfigSpecOwner, resolveTopMixinOwnership, suppressedOwner, threadOfLine, thrownByMixin, thrownOwner,
} from './crashStack.js';
import { bulletMods } from './loadBullets.js';
import { redactText } from './excerptRedaction.js';

const MOD_FILE_RE = /Mod File:\s*(.+)/i;
const DESCRIPTION_RE = /^Description:\s*(.+)/m;
const FAILURE_RE = /^[ \t]*Failure message:[ \t]*(.+)/gm;
const FAILURE_HEAD_RE = /^[ \t]*Failure message:[ \t]*(.+)/;
const EXCEPTION_MESSAGE_RE = /^[ \t]*Exception message:[ \t]*(.+)/;
const ISSUE_MOD_ID_RE = /\(([A-Za-z][\w-]*)\)/;
const MAX_DETAIL_LINES = 60;
const MAX_DETAIL_CHARS = 400;
const CAUSED_BY_RE = /^Caused by:\s*(.+)/m;
const EXCEPTION_LINE_RE = /^([a-z][\w.$]*(?:Exception|Error)):\s*(.+)/m;
const WATCHDOG_MS_RE = /single server tick took (\d+) milliseconds/i;
const WATCHDOG_SEC_RE = /single server tick took ([\d.]+)\s*seconds/i;
const STDOUT_PREFIX_RE = /^(?:\[[^\]]+\]\s*)?\[[^\]]+\/(?:INFO|WARN|ERROR|FATAL)\]\s*\[[^\]]+\]:\s*(?:\[[\w.$]*Bootstrap:realStdoutPrintln:\d+\]:|Bootstrap:realStdoutPrintln)\s*/;
// A panel level tag, after an optional bare HH:mm:ss time as some host panels print it ("13:15:19  [Error] ...").
const PANEL_LEVEL_RE = /^(?:\d{1,2}:\d{2}:\d{2}(?:\.\d{1,3})?\s+)?\[(Error|Fatal)\](?=\s)/;
const SINGLE_QUOTE_RE = /^> (?!>)/;
const SERVER_THREAD_RE = /\[(?:Server thread|Server Watchdog|main|Worker-Main-[^\]/]+)\/(?:INFO|WARN|ERROR|FATAL)\]|^\[\d{2}:\d{2}:\d{2} (?:ERROR|FATAL)\]/;
const CLIENT_THREAD_RE = /\[(?:Render thread|Client thread)\//;
const TRANSFORMER_MOD_RE = /TRANSFORMER\/([a-z][\w-]*)@[^/\s]+\/([^\s(]*)/gi;
const VANILLA_IDS = new Set(['minecraft', 'neoforge', 'forge', 'fabricloader', 'java', 'mc-bootstrap']);
const WATCHDOG_SEC_CORRUPT_THRESHOLD = 3_600_000_000;
const WATCHDOG_NOMINAL_MS = 60_000;

export function parseCrashSummary(text) {
  const lines = text.split(/\r?\n/);
  for (const line of lines) {
    const trimmed = line.trim();
    if (trimmed.startsWith('Description:')) {
      const desc = trimmed.slice('Description:'.length).trim();
      return desc.length > 200 ? desc.slice(0, 200) : desc;
    }
    if (trimmed.includes('Caused by:')) {
      return trimmed.length > 200 ? trimmed.slice(0, 200) : trimmed;
    }
    if (trimmed.includes('Mod File:') || trimmed.includes('Failure message:')) {
      return trimmed.length > 200 ? trimmed.slice(0, 200) : trimmed;
    }
  }
  const limit = Math.min(30, lines.length);
  for (let i = 0; i < limit; i++) {
    const s = lines[i].trim();
    if (s && !s.startsWith('----') && !s.includes('Time:')) {
      return s.length > 200 ? s.slice(0, 200) : s;
    }
  }
  return '';
}

// A "Mod File:" value is a path or jar name. FML also writes placeholders such as NO FILE INFO and <No mod information provided>.
export function usableModFile(value) {
  if (!value || value.startsWith('<')) return false;
  return /\.jar$/i.test(value) || /^[A-Za-z0-9_.+/\\:-]+$/.test(value);
}

function stripJar(raw) {
  let s = raw.trim();
  if (s.includes('/')) s = s.slice(s.lastIndexOf('/') + 1);
  if (s.includes('\\')) s = s.slice(s.lastIndexOf('\\') + 1);
  return s;
}

function parseCrashDetails(text) {
  const summary = parseCrashSummary(text);
  let modFile = '';
  // FML writes "<No mod information provided>" when it has no file. Use the first real one.
  const modFileRe = new RegExp(MOD_FILE_RE.source, 'gi');
  let mod;
  while ((mod = modFileRe.exec(text)) !== null) {
    const value = mod[1].trim();
    if (usableModFile(value)) {
      modFile = stripJar(value);
      break;
    }
  }
  let exception = '';
  for (const line of text.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (trimmed.includes('Caused by:')) {
      const cb = CAUSED_BY_RE.exec(trimmed);
      exception = cb ? truncate(cb[1].trim(), 200) : truncate(trimmed, 200);
      break;
    }
    if (!exception && /^[a-z][\w.$]*(?:Exception|Error):.+/.test(trimmed)) {
      exception = truncate(trimmed, 200);
    }
  }
  return { summary, modFile, exception };
}

function truncate(s, max) {
  return s.length > max ? `${s.slice(0, max)}…` : s;
}

function formatLabel(exception, modFile, summary) {
  const mf = modFile && !modFile.startsWith('java.lang.') ? modFile : '';
  if (exception && mf) return `${truncate(exception, 80)} (${mf})`;
  if (exception) return truncate(exception, 120);
  if (summary && summary !== 'Watching Server') return summary;
  return summary || '';
}

function matchWatchdogMilliseconds(haystack) {
  if (!haystack || !String(haystack).trim()) return null;
  const ms = WATCHDOG_MS_RE.exec(haystack);
  return ms ? parseInt(ms[1], 10) : null;
}

function matchWatchdogSeconds(haystack) {
  if (!haystack || !String(haystack).trim()) return null;
  const sec = WATCHDOG_SEC_RE.exec(haystack);
  if (!sec) return null;
  const seconds = Number.parseFloat(sec[1]);
  if (!Number.isFinite(seconds) || seconds < 0 || seconds > WATCHDOG_SEC_CORRUPT_THRESHOLD) {
    return WATCHDOG_NOMINAL_MS;
  }
  const asMs = Math.round(seconds * 1000);
  // Match Java: clamp when ms would overflow int (e.g. 60000004.00 seconds)
  if (asMs > 2147483647) return WATCHDOG_NOMINAL_MS;
  return Math.max(1, asMs);
}

/** G-03: extract watchdog duration in ms. Twin of CrashReportParser.extractWatchdogMs. */
export function extractWatchdogMs(text, exception = null, summary = null) {
  const combined = `${exception ?? ''} ${summary ?? ''}`;
  return matchWatchdogMilliseconds(combined)
    ?? matchWatchdogMilliseconds(text)
    ?? matchWatchdogSeconds(combined)
    ?? matchWatchdogSeconds(text);
}

/**
 * Unwraps leading Discord/markdown single-level quote prefixes when >= 25% of the first 40 lines
 * carry a single `> ` prefix, leaving RegistryDataLoader `>`/`>>` indentation trees intact.
 * Twin of LogLineNormalizer.unwrapWrapperPrefixes.
 */
export function unwrapWrapperPrefixes(lines) {
  if (!Array.isArray(lines) || !lines.length) return [];
  let quoted = 0;
  const checked = Math.min(lines.length, 40);
  for (let i = 0; i < checked; i++) {
    if (lines[i] != null && SINGLE_QUOTE_RE.test(lines[i])) quoted++;
  }
  const stripQuotes = checked > 0 && (quoted * 4) >= checked;
  return lines.map((line) => {
    const next = line == null ? '' : String(line);
    return stripQuotes ? next.replace(SINGLE_QUOTE_RE, '') : next;
  });
}

/**
 * Strips ModLauncher Bootstrap:realStdoutPrintln wrappers and optionally normalizes host panel
 * [Error] / [Fatal] prefixes into standard Log4j headers. Twin of LogLineNormalizer.normalizeLogLine.
 */
export function normalizeLogLine(line, allowPanelLevels = false) {
  if (line == null) return '';
  let next = String(line).replace(STDOUT_PREFIX_RE, '');
  if (allowPanelLevels) {
    const pm = PANEL_LEVEL_RE.exec(next);
    if (pm) {
      const lvl = pm[1].toLowerCase() === 'fatal' ? 'FATAL' : 'ERROR';
      next = `[00:00:00] [Server thread/${lvl}] [panel/Panel]:${next.slice(pm[0].length)}`;
    }
  }
  return next;
}

/**
 * Returns true when the line carries a dedicated-server thread or thread-less timestamped ERROR/FATAL
 * header, while rejecting client/render threads. Twin of LogLineNormalizer.isServerFatalThread.
 */
export function isServerFatalThread(line) {
  if (line == null || CLIENT_THREAD_RE.test(line)) return false;
  return SERVER_THREAD_RE.test(line);
}

/**
 * The report text without the stacks of other threads. A watchdog report ends in a dump of every thread, and a mod seen
 * only there did not stall the tick. Lines of a thread other than "Server thread" are cut, from its header to the next
 * thread header or the next "-- Section --" line. Twin of CrashReportParser.serverThreadView (LL4 patch 13).
 */
export function serverThreadView(text) {
  if (!text || !text.includes('"')) return text;
  const out = [];
  let other = false;
  for (const line of text.split(LINE_END)) {
    const thread = threadOfLine(line);
    if (thread != null) other = thread !== 'Server thread';
    else if (line.startsWith('-- ')) other = false;
    if (!other) out.push(line);
  }
  return out.join('\n') + '\n';
}

// A file with bare CR line ends reads the same as one with LF. The Java twin does the same.
/**
 * The text with "\n" line ends and its lines unwrapped the way the log normalizer reads a log: a "> " quote over a
 * pasted report and a Bootstrap:realStdoutPrintln prefix come off (LL5 Patch 12). Twin of CrashReportParser.plainText.
 */
function plainText(text) {
  const t = text.includes('\r') ? text.replace(/\r\n?/g, '\n') : text;
  if (!t.includes('> ') && !t.includes('realStdoutPrintln')) return t;
  return unwrapWrapperPrefixes(t.split('\n')).map((l) => normalizeLogLine(l, false)).join('\n');
}

const REPORT_HEADER = '---- Minecraft Crash Report ----';
// A line of a log: its time in brackets, or its date and time.
const LOG_LINE_RE = /^(?:\[\d{1,2}(?::\d\d|[A-Za-z]{3}\d{4})|\d{4}-\d\d-\d\d[T ]\d\d:\d\d)/m;
// The loader says in these sections which mods it could not load.
const LOAD_ISSUE_RE = /^-- Mod loading issue for:[ \t]{0,20}([a-z][a-z0-9_-]{1,63})[ \t]{0,20}--/gm;

/**
 * The report of a text that also holds other things: from its header line on, and without what follows
 * "-- System Details --", where no stack stands. It also ends at a second report and at the first log line after its
 * description, so a report or a log pasted above or under it never names a mod. Twin of CrashReportParser.reportPart.
 */
function reportPart(text) {
  const head = text.indexOf(REPORT_HEADER);
  const from = head < 0 ? 0 : head;
  const to = text.indexOf('\n-- System Details --', from);
  let part = text.slice(from, to < 0 ? text.length : to);
  const second = head < 0 ? -1 : part.indexOf(REPORT_HEADER, REPORT_HEADER.length);
  if (second >= 0) part = part.slice(0, second);
  const body = part.startsWith('Description:') ? 0 : part.indexOf('\nDescription:') + 1;
  if (body === 0 && !part.startsWith('Description:')) return part;
  const again = part.indexOf('\nDescription:', body);
  if (again >= 0) part = part.slice(0, again);
  const log = LOG_LINE_RE.exec(part.slice(body));
  return log ? part.slice(0, body + log.index) : part;
}

const MAX_SAID_LINES = 20;
const CLIENT_TYPE_RE = /^\s*Type: (?:Integrated Server|Client) \(/;
// A report of a failed load has no Type line; the loader then says what it launched.
const CLIENT_TARGET_RE = /^\s*ModLauncher launch target: [A-Za-z_-]*client/;
const SERVER_TYPE_RE = /^\s*Type: /;

/**
 * What the loader says under its own exception of a report ("- Example Mod (examplemod) has failed to load correctly" and
 * the line under it), up to the first frame. Empty when the thrown exception is not the loader's.
 */
function loaderSaid(text) {
  const out = [];
  let open = false;
  for (const line of reportLines(text)) {
    if (line.startsWith('-- ') || /^\s*(?:at |\.\.\. |Suppressed:)/.test(line)) break;
    if (open) {
      if (line.startsWith('Caused by:')) break;
      if (line.trim()) out.push(line.slice(0, MAX_DETAIL_CHARS));
      if (out.length >= MAX_SAID_LINES) break;
    } else open = /^\S*ModLoadingException:/.test(line);
  }
  return out.join('\n');
}

/** True when the report's own system details say it is from a physical client. */
function clientReport(text) {
  const at = text.indexOf('\n-- System Details --');
  if (at < 0) return false;
  const details = text.slice(at).split(LINE_END);
  const line = details.find((l) => SERVER_TYPE_RE.test(l));
  return line != null ? CLIENT_TYPE_RE.test(line) : details.some((l) => CLIENT_TARGET_RE.test(l));
}

/** The mods of the "-- Mod loading issue for: id --" sections, in order, each once. */
function loadIssueMods(part) {
  const out = new Set();
  for (const m of part.matchAll(LOAD_ISSUE_RE)) {
    if (m[1] !== 'error' && m[1] !== 'null' && !VANILLA_IDS.has(m[1])) out.add(m[1]);
  }
  return [...out];
}

/** The ids with a TRANSFORMER/id@version frame anywhere in the text: such a mod is loaded. */
function transformerIds(text) {
  const out = new Set();
  for (const m of text.matchAll(TRANSFORMER_MOD_RE)) out.add(m[1].toLowerCase());
  return out;
}

/**
 * What the report proves about the mod that threw: {id, unclear, inside, link, failed}. unclear means the report names
 * several mods or an unproven one, so no later reader may pick one. installed is used only to check the id of a mixin
 * handler or a loader bullet. Twin of CrashReportParser.ownerOf.
 */
export function ownerOfReport(reportText, installed) {
  const none = { id: null, unclear: false, inside: null, link: null, failed: [] };
  if (!reportText) return none;
  const rawText = plainText(reportText);
  const known = installed ? new Set([...installed].map((x) => String(x).toLowerCase())) : new Set();
  const text = reportPart(serverThreadView(rawText));
  const lines = reportLines(text);
  const list = blocks(lines);
  const loaded = transformerIds(rawText);
  const accepted = new Set([...known, ...loaded]);
  const mixinAccepted = known.size ? accepted : null;
  if (list.some((b) => b.head.includes('ModLoadingException'))) {
    if (list.length > 1) {
      const innerMixin = resolveTopMixinOwnership(list.slice(1), mixinAccepted);
      if (innerMixin.id) return { ...none, id: innerMixin.id };
    }
    const end = lines.findIndex((l) => l.startsWith('-- '));
    const failed = bulletMods(lines, 0, end < 0 ? lines.length : end,
      (id) => known.size === 0 || known.has(id) || loaded.has(id));
    if (failed.length === 1) return { ...none, id: failed[0] };
    if (failed.length > 1) return { ...none, unclear: true, failed };
  }
  const issues = loadIssueMods(text);
  if (issues.length === 1) {
    const sectionMixin = sectionTopMixin(lines, mixinAccepted);
    if (sectionMixin.id) return { ...none, id: sectionMixin.id };
    return { ...none, id: issues[0] };
  }
  if (issues.length > 1) return { ...none, unclear: true, failed: issues };
  // The thrown stack goes on after the lines that are read, so its cause was not seen.
  if (firstSection(lines) > MAX_LINES) return { ...none, unclear: true, missing: true };
  const link = linkError(list, rawText, known);
  if (link) {
    const id = (link.kind === 'no_such_method' || (!link.receiver && link.caller) ? link.caller : link.receiver) ?? null;
    return { ...none, id, unclear: id == null, link };
  }
  const thrown = thrownOwner(list, known, extractWatchdogMs(rawText) != null);
  if (thrown.id || thrown.unclear) return { ...none, ...thrown };
  if (hostError(list)) return { ...none, inside: insideLibrary(list) };
  const hung = suppressedOwner(list, known);
  if (hung.id || hung.unclear) return { ...none, ...hung };
  const foreign = firstClass(list);
  if (foreign) return clientClassOfAnother(list) ? { ...none, unclear: true } : { ...none, firstClass: foreign };
  const section = list.suppressed.length || list.some((b) => b.frames.length) ? sectionOwner(lines, known) : collapsedOwner(text, known);
  if (section) return clientClassOfAnother(list) ? { ...none, unclear: true } : { ...none, ...section };
  return { ...none, inside: insideLibrary(list) };
}

/** The index of the first line after the thrown stack, or the number of lines. */
function firstSection(lines) {
  const at = lines.findIndex((l) => l.startsWith('-- ') || l.startsWith('A detailed walkthrough'));
  return at < 0 ? lines.length : at;
}

// A frame of a report whose line ends were lost, so it stands in the middle of a line.
const COLLAPSED_FRAME = /\bat ([^\s(]{1,400}\.[^\s(.]{1,200})\(/g;

/**
 * A report that lost its line ends has no line that is a frame. With a "Caused by:" it cannot be told which exception a frame
 * belongs to, so it then names a mod only when every frame that says anything says the same mod. A suppressed stack names none.
 */
function collapsedOwner(part, known) {
  if (part.includes('Suppressed:') || part.includes('StackOverflowError') || hostError([{ head: part }])) return null;
  const frames = [...part.matchAll(COLLAPSED_FRAME)].map((m) => placeFrame(m[1]));
  // With no second exception the frames are in their order.
  if (!part.includes('Caused by:')) return framesOwner(frames, known);
  const all = frames.map((f) => framesOwner([f], known)).filter(Boolean);
  return all.length && all.every((o) => !o.unclear && o.id === all[0].id) ? all[0] : null;
}

/** Resolves top Mixin handler ownership across section stacktraces. Twin of CrashReportParser.sectionTopMixin. */
function sectionTopMixin(lines, accepted) {
  const list = [];
  let frames = [];
  let suppressed = false;
  for (let i = firstSection(lines); i <= lines.length; i++) {
    const line = i === lines.length ? '' : lines[i];
    if (i === lines.length || line.startsWith('-- ')) {
      if (frames.length) {
        list.push({ head: '', frames });
        frames = [];
      }
      suppressed = false;
      continue;
    }
    const stripped = line.trim();
    if (stripped.startsWith('Caused by:') || stripped.startsWith('Caused by ')) {
      if (frames.length) {
        list.push({ head: '', frames });
        frames = [];
      }
      suppressed = false;
      continue;
    }
    if (stripped.startsWith('Suppressed:')) {
      suppressed = true;
      continue;
    }
    const f = suppressed ? null : frameOfLine(line);
    if (f) frames.push(f);
  }
  const explicit = explicitIds(list);
  for (let b = list.length - 1; b >= 0; b--) {
    const configOwner = resolveModConfigSpecOwner(list[b].frames, accepted, explicit);
    if (configOwner) return { id: configOwner, unclear: false };
  }
  return resolveTopMixinOwnership(list, accepted);
}

/** What the sections after the thrown stack prove, the first that says anything. A suppressed stack is no part of the failure. */
function sectionOwner(lines, known) {
  let suppressed = false;
  let frames = [];
  for (let i = firstSection(lines); i <= lines.length; i++) {
    if (i === lines.length || lines[i].startsWith('-- ')) {
      const o = framesOwner(frames, known, false);
      if (o) return o;
      frames = [];
      suppressed = false;
      continue;
    }
    if (lines[i].trim().startsWith('Suppressed:')) suppressed = true;
    const f = suppressed ? null : frameOfLine(lines[i]);
    if (f) frames.push(f);
  }
  return null;
}

/** G-01: the mod the report proves, or null. Frames of other threads in a thread dump do not count. A wrapper never names the cause. */
export function extractPrimaryModId(rawText, installed) {
  return ownerOfReport(rawText, installed).id;
}

/** Leading tabs and spaces; a blank line counts as no indent so it ends a block. */
function indentOf(line) {
  if (line.trim() === '') return -1;
  let n = 0;
  while (n < line.length && (line[n] === '\t' || line[n] === ' ')) n++;
  return n;
}

/**
 * The words under each "Failure message:" line and each "Exception message:" line, one per line.
 * Lines under a failure message start with the lowercase id from that message's brackets, as "id: text".
 * Twin of CrashReportParser.failureDetail in Java.
 */
export function failureDetail(text) {
  const out = new Set();
  const lines = text.split(/\r\n|[\n\r\v\f]/);
  for (let i = 0; i < lines.length && out.size < MAX_DETAIL_LINES; i++) {
    const head = FAILURE_HEAD_RE.exec(lines[i]);
    const exc = head ? null : EXCEPTION_MESSAGE_RE.exec(lines[i]);
    if (head) {
      const indent = indentOf(lines[i]);
      const id = ISSUE_MOD_ID_RE.exec(head[1]);
      const prefix = id ? id[1].toLowerCase() + ': ' : '';
      for (let j = i + 1; j < lines.length && indentOf(lines[j]) > indent; j++) {
        const detail = lines[j].trim();
        if (detail && out.size < MAX_DETAIL_LINES) out.add(prefix + detail.slice(0, MAX_DETAIL_CHARS));
      }
    } else if (exc) {
      const detail = exc[1].trim();
      if (detail) out.add(detail.slice(0, MAX_DETAIL_CHARS));
    }
  }
  return [...out].join('\n');
}

/**
 * @param {Set<string>|string[]} [installed] installed mod ids. Given, a frame that no TRANSFORMER names is read by the
 *   shared resolver and names the one installed mod it points at. Not given, the output is as before.
 * @param {Set<string>|string[]} [knownIds] mod ids that only check a handler or bullet id (default: installed)
 */
export function parseCrashReport(rawText, fileName, mtimeIso, installed, knownIds = installed) {
  // Redacted up front, so every field cut to a length later was cleaned before the cut.
  const text = redactText(plainText(rawText));
  const lines = text.split(LINE_END);
  const quote = lines[0]?.length > 200 ? lines[0].slice(0, 200) : (lines[0] || '');
  // A log or a second report pasted into the file says nothing about this crash.
  const part = reportPart(text);
  const details = parseCrashDetails(part);
  const desc = DESCRIPTION_RE.exec(part);
  // Every distinct "Failure message:" line, one per line: a report can have several loading issues.
  const failure = [...new Set([...part.matchAll(FAILURE_RE)].map((m) => m[1].trim()))].join('\n');
  const detail = failureDetail(part);
  const causedBy = CAUSED_BY_RE.exec(part);
  const excLine = EXCEPTION_LINE_RE.exec(part);
  const thrown = blocks(reportLines(reportPart(serverThreadView(text))));
  const watchdogMs = extractWatchdogMs(text, details.exception, details.summary);
  const owner = ownerOfReport(text, knownIds);
  const primaryModId = owner.id;

  const stackFrames = [];
  // Frames of other threads in a thread dump are not the stalled tick, so they never name a mod.
  for (const line of reportPart(serverThreadView(text)).split(LINE_END)) {
    const m = /^\tat\s+((?:LAYER PLUGIN\/)?\S+)\((.+?)\)/.exec(line);
    if (m && stackFrames.length < 8 && !isFramework(classPart(m[1]))) {
      const xf = /TRANSFORMER\/([a-z][\w-]*)@[^/\s]+\//i.exec(line);
      const frame = { method: m[1], location: redactText(m[2]) };
      if (xf) {
        const id = xf[1].toLowerCase();
        if (!VANILLA_IDS.has(id)) frame.mod_id = id;
      } else if (installed) {
        const guessed = resolveFrame(`${classPart(m[1])}(`, installed);
        if (guessed && !VANILLA_IDS.has(guessed)) frame.mod_id = guessed;
      }
      stackFrames.push(frame);
    }
  }

  const report = {
    file: fileName,
    time: mtimeIso || new Date().toISOString(),
    quote,
    summary: details.summary,
    mod_file: details.modFile || undefined,
    exception: details.exception || undefined,
    display_label: formatLabel(details.exception, details.modFile, details.summary),
  };
  const memoryLine = /^\s*Memory:\s*(.+)$/m.exec(text);
  if (memoryLine) report.memory_line = memoryLine[1].trim();
  if (desc) report.description = desc[1].trim();
  if (failure) report.failure_message = failure;
  if (detail.trim()) report.failure_detail = detail;
  const said = loaderSaid(part);
  if (said) report.loader_said = said;
  if (clientReport(text)) report.client_report = true;
  if (causedBy) report.caused_by = causedBy[1].trim();
  if (excLine) report.root_exception = `${excLine[1]}: ${excLine[2]}`.trim();
  if (watchdogMs != null) report.watchdog_tick_ms = watchdogMs;
  if (primaryModId) report.primary_mod_id = primaryModId;
  const heads = mixinHeads(thrown);
  if (heads.length) report.mixin_causes = heads.join('\n');
  if (thrownByMixin(thrown)) report.thrown_by_mixin = true;
  if (owner.unclear) report.owner_unclear = true;
  if (owner.missing) {
    report.owner_cut = true;
    delete report.mod_file;
  }
  if (owner.firstClass) report.first_class = owner.firstClass;
  if (owner.failed.length) report.failed_mods = owner.failed;
  if (owner.inside) report.inside_library = owner.inside;
  if (owner.link) report.link_error = owner.link;
  if (stackFrames.length) report.stack_frames = stackFrames;
  // The text fields show on screen and in facts.json, so they are redacted here, before anything renders them.
  for (const k of ['quote', 'summary', 'exception', 'display_label', 'description', 'failure_message', 'failure_detail', 'caused_by', 'root_exception', 'mixin_causes', 'loader_said']) {
    if (typeof report[k] === 'string') report[k] = redactText(report[k]);
  }
  return report;
}

/**
 * @param {{ name: string, content: string, mtime?: number }[]} crashFiles
 * @param {number} cutoffEpochSec
 * @param {Set<string>|string[]} [knownIds] the mods of this server, to check a handler or bullet id
 */
export function scanCrashReports(crashFiles, cutoffEpochSec, knownIds) {
  const reports = [];
  const events = [];
  const sorted = [...crashFiles].sort((a, b) => (b.mtime || 0) - (a.mtime || 0));

  for (const f of sorted) {
    const mtime = f.mtime || Math.floor(Date.now() / 1000);
    if (mtime < cutoffEpochSec) continue;
    const when = new Date(mtime * 1000).toISOString();
    const report = parseCrashReport(f.content, f.name, when, undefined, knownIds);
    reports.push(report);
    events.push({
      time: when,
      type: 'crash_report',
      source: 'upload',
      detail: report.display_label || report.summary || f.name,
      importance: 10,
    });
  }
  return { reports, events };
}
