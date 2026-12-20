/**
 * Port of CrashClassifier.java (1.0.13 + 1.0.16 CA parity failure kinds).
 */
import * as ModListGate from './modListGate.js';
import * as MixinConfigIndex from './mixinConfigIndex.js';
import * as VersionCompare from './rulebook/versionCompare.js';
import { hint, say, template } from './hintText.js';
import { isFramework, classPart } from './framePackages.js';
import { serverThreadView } from './crashScanner.js';
import { bulletText } from './loadBullets.js';
import { fatalEntryTexts, fatalText, loudText } from './logFatalCrash.js';
import { isBuiltinClientOnly } from './modSideScorer.js';
import { isWrapper } from './modResolver.js';
import { dependencyInstalledState, stateMeansNotInstalled, isVanillaNamespace } from './modErrorCategory.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

export const FK_MOD_RUNTIME = 'mod_runtime';
export const FK_MOD_LOAD_DEPENDENCY = 'mod_load_dependency';
export const FK_MOD_LOAD_FAILED = 'mod_load_failed';
export const FK_MOD_LOAD_SCRIPT = 'mod_load_script';
export const FK_MOD_LOAD_MIXIN = 'mod_load_mixin';
export const FK_MOD_LOAD_MIXIN_CONFLICT = 'mod_load_mixin_conflict';
export const FK_MOD_LOAD_DUPLICATE = 'mod_load_duplicate';
export const FK_MOD_LOAD_CONFIG = 'mod_load_config';
export const FK_MOD_LOAD_ASSET = 'mod_load_asset';
export const FK_MOD_LOAD_WORLDGEN = 'mod_load_worldgen';
export const FK_MOD_LOAD_COMPAT = 'mod_load_compat';
export const FK_MOD_LOAD_ECOSYSTEM = 'mod_load_ecosystem';
export const FK_MOD_CLIENT_ON_SERVER = 'mod_client_on_server';
export const FK_PLATFORM_MISMATCH = 'platform_mismatch';
export const FK_ENV_LOCK = 'env_lock';
export const FK_WORLD_NBT_CORRUPT = 'world_nbt_corrupt';
export const FK_WATCHDOG = 'watchdog';
export const FK_WATCHDOG_FOLLOWUP = 'watchdog_followup';
export const FK_WATCHDOG_PREGEN = 'watchdog_pregen';
export const FK_HOST_RESOURCE = 'host_resource';
export const FK_LOADER = 'loader';
export const FK_UNKNOWN = 'unknown';
export const CREATE_ISSUE_CONTRAPTION = 'contraption_collision';

const CREATE_NULL_AXIS = /mf\.axis"?\s+is null/;
const CREATE_CONTRAPTION_EVIDENCE = /ContraptionCollision|ControlledContraptionEntity|ContinuousOBBCollider|mf\.axis|(?:create.*(?:contraption|collision)|(?:contraption|collision).*create)/i;
const EXCEPTION_CLASS = /\b((?:java|javax|sun|jdk)\.[\w.$]+(?:Error|Exception))\b/;
const CREATE_HOT_FRAME = /TRANSFORMER\/create@[^/\s]+\/(com\.simibubi\.create\.[\w.$]+)\.(\w+)\(/i;

const PREGEN_STALL_MODS = new Set(['squaremap', 'bluemap', 'chunky', 'dynmap', 'journeymap', 'distanthorizons']);
const PLACEHOLDER_MOD_IDS = new Set([
  '<no mod information provided>',
  'no mod information provided',
  'java.lang.error',
  'error',
  'null',
  'unknown',
]);
const VANILLA_IDS = new Set(['minecraft', 'neoforge', 'forge', 'fabricloader', 'java', 'mc-bootstrap']);
const JAR_SUFFIX_TAGS = new Set(['neoforge', 'forge', 'fabric', 'quilt', 'mc', 'server', 'universal', 'all']);

const MIXIN_INIT_CONFIG = /MixinInitialisationError:\s*Error initialising mixin config\s+(\S+)/i;
const CLASS_METADATA_MISSING = /ClassMetadataNotFoundException:\s*(\S+)/i;
const CREATE_MISSING_CLASS = /(?:ClassNotFoundException|NoClassDefFoundError):\s*(?:com[./]simibubi[./]create[./](?!foundation[./]ponder[./]PonderWorld\b)|com[./]jozufozu[./]flywheel|dev[./]engine_room[./]flywheel|net[./]createmod)/i;
const CREATE_OR_RAILWAYS_CODE = /com[./]simibubi[./]create[./]|com[./]railwayteam[./]/i;
const EPICFIGHT_MISSING = /(?:ClassNotFoundException|NoClassDefFoundError):\s*yesman[./]epicfight/i;
const AZURELIB_MISSING = /(?:ClassNotFoundException|NoClassDefFoundError):\s*mod[./]azure[./]azurelib/i;
const UNSUPPORTED_CLASS_VERSION = /java\.lang\.UnsupportedClassVersionError:\s*([\w$/]+) has been compiled by a more recent version of the Java Runtime \(class file version (\d+)(?:\.\d+)?\), this version of the Java Runtime only recognizes class file versions up to (\d+)/i;
// The loader's class reader (ASM) met a class newer than Java 21 (major 65); 65 itself is not a version problem.
const ASM_MAJOR_VERSION = /Unsupported class file major version (6[6-9]|7\d)\b/;
// The module loader read a class file newer than the running Java (major 65 and up).
const MODULE_DESCRIPTOR_VERSION = /InvalidModuleDescriptorException:\s*Unsupported major\.minor version ((?:6[5-9]|7\d))\.\d/i;
// The loader refused to start on an older Java.
const REQUIRES_NEWER_JAVA = /Current Java is (\d+) but we require at least (\d+)/;
const ENV_LOCK = /java\.nio\.file\.FileSystemException:\s*(.+?):\s*The process cannot access the file because it is being used by another process/i;
const ENV_LOCK_SESSION = /Exception(?:WorldConflict)?:\s+(?![^\n]*?Exception(?:WorldConflict)?:\s)(\S[^\n]*?session\.lock):\s*already locked/i;

function str(o, key) {
  return o?.[key] ?? null;
}

export function sanitizeModId(raw, installed = null) {
  if (!raw || !String(raw).trim()) return null;
  let s = String(raw).trim();
  if (s.endsWith('.jar')) s = s.slice(0, -4);
  if (s.includes('/')) s = s.slice(s.lastIndexOf('/') + 1);
  if (s.includes('\\')) s = s.slice(s.lastIndexOf('\\') + 1);
  let lower = s.toLowerCase();
  if (PLACEHOLDER_MOD_IDS.has(lower) || lower.includes('<no mod')) return null;
  if (lower.startsWith('java.') || lower === 'error') return null;
  // Jar names carry versions and loader tags after the id: supplementaries-1.21-3.2.0-neoforge
  while (s.includes('-')) {
    const tail = s.slice(s.lastIndexOf('-') + 1);
    if (!/\d/.test(tail) && !JAR_SUFFIX_TAGS.has(tail.toLowerCase())) break;
    s = s.slice(0, s.lastIndexOf('-'));
    lower = s.toLowerCase();
  }
  if (PLACEHOLDER_MOD_IDS.has(lower) || VANILLA_IDS.has(lower)) return null;
  // A mod id is lower case letters, digits, underscore, dot and hyphen, and starts with a letter. "no file info" and
  // display names such as "[xx] some-mod" are not ids (LL4 task 7).
  // An id the server has installed passes even when its shape is odd; installed holds lower-case ids.
  if (!/^[a-z][a-z0-9_.-]*$/.test(lower)) return installed && installed.has(lower) ? lower : null;
  return lower;
}

const NOT_READY_MESSAGE = /\b(?:is|was|are|not yet|isn't)?\s*not\s+(?:yet\s+)?(?:loaded|ready|initiali[sz]ed|available|started|registered)\b/i;
const MOD_FRAME = /TRANSFORMER\/([a-z][\w-]*)@[^/\s]+\/([\w.$]+)\.[\w$<>]+(?=[\s(]|$)/gi;
const PROVIDER_CLASS = /(Provider|Api|API|Accessor)$/;

/**
 * A missing method between two mods (LL4 G3), from the parser's link_error: { kind, mod, other }, or null. 'calls': mod
 * called a method that other does not have. 'lacks': mod does not have a method that other asked it for. Both owners are
 * proven by the report, or nothing is said. Twin of CrashClassifier.linkMismatch.
 */
function linkMismatch(crash) {
  const e = crash?.link_error;
  if (!e || typeof e !== 'object') return null;
  const lacks = e.kind === 'abstract_method';
  const mod = (lacks ? e.receiver : e.caller) ?? null;
  const other = e.target ?? null;
  if (!mod || !other || mod === other || VANILLA_IDS.has(other)) return null;
  return { kind: lacks ? 'lacks' : 'calls', mod, other };
}

/**
 * When the mod that threw is only a provider that was not ready yet, the fault is in the mod that called it.
 * Returns [thrower, caller], or null. Same rule as the Java classifier.
 */
function calledTooEarly(exception, scan, known = null) {
  if (!scan) return null;
  const ex = exception || '';
  let thrower = null;
  const re = new RegExp(MOD_FRAME.source, 'gi');
  let m;
  while ((m = re.exec(scan)) !== null) {
    const id = sanitizeModId(m[1], known);
    if (!id || VANILLA_IDS.has(id) || isFramework(m[2])) continue;
    if (thrower == null) {
      thrower = id;
      const cls = m[2].slice(m[2].lastIndexOf('.') + 1);
      if (!PROVIDER_CLASS.test(cls) || !NOT_READY_MESSAGE.test(ex)) return null;
    } else if (id !== thrower) {
      return [thrower, id];
    }
  }
  return null;
}

export function stackBlob(crash) {
  const light = str(crash, 'light_stack');
  if (light && light.trim()) return light;
  const frames = crash?.stack_frames;
  if (!Array.isArray(frames)) return '';
  let out = '';
  for (const f of frames) {
    if (f && typeof f === 'object') {
      if (f.method != null) out += `${f.method} `;
      if (f.mod_id != null) out += `${f.mod_id} `;
    }
  }
  return out;
}

function appendScan(parts, value) {
  if (value == null || !String(value).trim()) return;
  parts.push(String(value));
}

/** Prefer crash body; when scanning a long log, use last ~1000 lines. */
export function buildScanText(crash, stackText) {
  return joinText(crash, stackText, loudText);
}

/** The part of the scan text that is the failure itself: for a log row its fatal entries only. */
export function failureText(crash) {
  const said = str(crash, 'loader_said');
  const text = joinText(crash, stackBlob(crash), fatalText);
  return said == null ? text : `${text}\n${said}`;
}

function joinText(crash, stackText, ofLog) {
  const parts = [];
  appendScan(parts, str(crash, 'quote'));
  appendScan(parts, str(crash, 'exception'));
  appendScan(parts, str(crash, 'root_exception'));
  appendScan(parts, str(crash, 'caused_by'));
  appendScan(parts, str(crash, 'mixin_causes'));
  appendScan(parts, str(crash, 'failure_message'));
  appendScan(parts, str(crash, 'failure_detail'));
  appendScan(parts, str(crash, 'description'));
  appendScan(parts, str(crash, 'summary'));
  appendScan(parts, stackText);
  const excerpt = str(crash, 'log_excerpt');
  appendScan(parts, str(crash, 'source') === 'latest_log' ? ofLog(excerpt) : excerpt);
  // The loader colours the names in its sentences.
  const full = parts.join('\n').replace(/§[0-9a-fk-or]/gi, '');
  const lines = full.split(/\r?\n/);
  if (lines.length <= 1000) return full;
  return lines.slice(-1000).join('\n');
}

function normalizeContext(ctx) {
  if (!ctx) {
    return { mods: null, mixinIndex: MixinConfigIndex.empty(), bootFailed: false };
  }
  const mods = ctx.mods ?? null;
  const mixinIndex = ctx.mixinIndex
    || (mods ? MixinConfigIndex.fromMods(mods) : MixinConfigIndex.empty());
  return {
    mods,
    mixinIndex,
    bootFailed: !!ctx.bootFailed,
  };
}

/** Orders by VersionCompare, the twin of the Java one; a pair it cannot order reads as equal. */
export function compareVersions(a, b) {
  const r = VersionCompare.compare(String(a), String(b));
  return r === 'less' ? -1 : r === 'greater' ? 1 : 0;
}

/** The lower-case ids of the installed mods, or null when no mod list is known. */
export function installedIdSet(mods) {
  if (!Array.isArray(mods) || mods.length === 0) return null;
  const out = new Set();
  for (const mod of mods) {
    if (!mod || typeof mod !== 'object') continue;
    const mid = str(mod, 'id') || str(mod, 'mod_id');
    if (mid) out.add(String(mid).toLowerCase());
  }
  return out;
}

function modVersion(mods, id) {
  if (!Array.isArray(mods) || !id) return null;
  for (const mod of mods) {
    if (!mod || typeof mod !== 'object') continue;
    const mid = str(mod, 'id') || str(mod, 'mod_id');
    if (mid && mid.toLowerCase() === id.toLowerCase()) return str(mod, 'version');
  }
  return null;
}

function stripTrailingPunct(s) {
  if (s == null) return null;
  return String(s).replace(/[,:;]+$/, '').trim();
}

function isVanillaPackage(pkg) {
  if (!pkg || !String(pkg).trim()) return false;
  const p = String(pkg).replace(/\//g, '.').toLowerCase();
  return p.startsWith('net.minecraft') || p.startsWith('com.mojang') || p === 'minecraft';
}

/**
 * The mixin config names in a line: a word that ends in .json, with no "refmap" from its start on, as the Java pattern
 * MIXIN_JSON_TOKEN reads it. One pass, so a line of any length takes linear time.
 */
export function extractMixinConfigs(line) {
  const configs = [];
  const text = String(line ?? '');
  for (const m of text.matchAll(/[\w.-]+/g)) {
    const run = m[0];
    // "pl:mixin:APP:x.mixins.json:Class" in a frame lists the mixins of a class, whether they failed or not.
    if (text.startsWith('APP:', m.index - 4)) continue;
    const low = run.toLowerCase();
    let start = low.lastIndexOf('refmap') + 1;
    // The first place at or after start where a word begins or ends.
    while (start < run.length && /\w/.test(run[start]) === /\w/.test(run[start - 1] ?? '')) start += 1;
    let end = low.lastIndexOf('.json');
    while (end > start && /\w/.test(run[end + 5] ?? '')) end = low.lastIndexOf('.json', end - 1);
    if (end > start) configs.push(run.slice(start, end + 5));
  }
  return configs;
}

function resolveMixinMod(ctx, config) {
  if (!ctx || !config) return null;
  const hit = ctx.mixinIndex.resolve(config);
  return hit ? hit.modId : null;
}

function classification(category, failureKind, suspectModId, primaryModId, stallModId, fixHints, details = {}) {
  return {
    category,
    failure_kind: failureKind,
    suspect_mod_id: suspectModId,
    primary_mod_id: primaryModId,
    stall_mod_id: stallModId,
    fix_hints: fixHints,
    details,
  };
}

/** CA-01: mixin config initialisation failure → mod_load_mixin */
export function classifyMixinInit(scanText, ctx, fallbackPrimary) {
  if (!scanText || !String(scanText).trim()) return null;
  const lower = scanText.toLowerCase();
  let clearInit = lower.includes('mixininitialisationerror')
    || lower.includes('error initialising mixin config');
  let config = null;
  const init = MIXIN_INIT_CONFIG.exec(scanText);
  if (init) {
    config = stripTrailingPunct(init[1]);
    clearInit = true;
  }

  let detail = null;
  if (lower.includes('compatibility level') || lower.includes('java/asm') || lower.includes('asm api')) {
    detail = 'java_asm_level';
  } else if (lower.includes('invalid resource') || lower.includes('corrupt')) {
    detail = 'corrupt_config';
  }

  if (CLASS_METADATA_MISSING.test(scanText)) {
    detail = 'missing_class';
  }

  if (config == null && !clearInit) {
    const configs = extractMixinConfigs(scanText);
    if (configs.length !== 1) return null;
    if (!lower.includes('mixin') && !lower.includes('spongepowered.asm')) return null;
    config = configs[0];
    clearInit = true;
  }

  if (!clearInit && config == null && detail == null) return null;
  if (!clearInit && detail == null) return null;
  if (!clearInit && detail !== 'missing_class') return null;
  if (!clearInit && detail === 'missing_class'
    && !lower.includes('mixin') && !lower.includes('spongepowered')) {
    return null;
  }

  let primary = null;
  if (config != null) {
    const hit = ctx.mixinIndex.resolve(config);
    if (hit) primary = hit.modId;
    else if (init && config.endsWith('.mixins.json')) {
      // The usual name of a mod's own config. The mod must be installed.
      const own = config.slice(0, -'.mixins.json'.length);
      const have = installedIdSet(ctx.mods);
      primary = !VANILLA_IDS.has(own) && !isWrapper(own) && have && have.has(own) ? own : null;
    }
  }
  const details = {};
  if (config != null) details.mixin_config = config;
  if (detail != null) details.exception_detail = detail;
  const hints = [];
  if (primary != null) {
    hints.push(`Update or temporarily remove mod '${primary}' (mixin config ${config != null ? config : '?'}).`);
  } else if (config != null) {
    hints.push(`Mixin config '${config}' failed to load. Identify the owning mod and update or remove it.`);
  } else {
    hints.push('A mixin failed during class lookup. Update recent mods or check mixin conflicts.');
  }
  if (detail === 'java_asm_level') {
    hints.push('Check the Java version required by the mixin config (ASM compatibility level).');
  }
  return classification(
    'mod',
    FK_MOD_LOAD_MIXIN,
    primary,
    primary != null ? primary : fallbackPrimary,
    null,
    hints,
    details,
  );
}

// Same text as the rule crash.mod.mixin-injection-failed. The rule decides; this reads the owner.
const MIXIN_INJECTION_TEXT = /Critical injection failure|failed injection check|Mixin application of \S+ from [^()\n]{1,100}\([a-z][a-z0-9_.-]*\) has failed/i;
const MIXIN_APPLICATION_ID = /Mixin application of \S+ from [^()\n]{1,100}\(([a-z][a-z0-9_]{0,63}(?:[-.][a-z0-9_]{1,63}){0,8})\) has failed/gi;
const MIXIN_OWNER_ID = /^[a-z][a-z0-9_]{0,63}(?:[-.][a-z0-9_]{1,63}){0,8}/;
const MAX_MIXIN_WORD = 400;

/** The config of a "config.json:Class" word, without what opens it, or null. */
function mixinConfigOf(word) {
  const at = word.lastIndexOf('.json:');
  if (at <= 0 || at + '.json:'.length >= word.length) return null;
  const head = word.slice(0, at);
  let from = head.length;
  while (from > 0 && /[\w.-]/.test(head[from - 1])) from--;
  // "pl:mixin:APP:x.mixins.json:Class from mod x" in a frame lists every mixin of a class, whether it failed or not.
  if (from === head.length || head.slice(0, from).endsWith('APP:')) return null;
  return head.slice(from).toLowerCase();
}

/** True when a part of the config name is the id, alone or with a suffix: betamod.mixins, mixins.betamod-common. */
function configAgrees(config, id) {
  return config != null && config.split('.').some((p) => p === id || p.startsWith(id + '-') || p.startsWith(id + '_'));
}

/** Every "x from mod y" pair as [config or null, id or null]: the word before the marker and the id after it. */
function mixinFromMod(text) {
  const out = [];
  const low = text.toLowerCase();
  for (let at = low.indexOf(' from mod '); at >= 0; at = low.indexOf(' from mod ', at + 1)) {
    const start = Math.max(0, at - MAX_MIXIN_WORD);
    const before = text.slice(start, at);
    const word = before.slice(Math.max(before.lastIndexOf(' '), before.lastIndexOf('\n')) + 1);
    const after = low.slice(at + ' from mod '.length, at + ' from mod '.length + MAX_MIXIN_WORD);
    const m = MIXIN_OWNER_ID.exec(after);
    out.push([mixinConfigOf(word), m ? m[0] : null]);
  }
  // "Mixin apply for mod y failed config.json:Class"
  const marker = 'mixin apply for mod ';
  for (let at = low.indexOf(marker); at >= 0; at = low.indexOf(marker, at + 1)) {
    const words = low.slice(at + marker.length, at + marker.length + MAX_MIXIN_WORD).split(' ');
    const m = MIXIN_OWNER_ID.exec(words[0]);
    if (m && words[1] === 'failed' && words[2]) out.push([mixinConfigOf(words[2]), m[0]]);
  }
  return out;
}

/** The configs written as "config.json:Class" anywhere in the text, with the .json. */
function mixinConfigWords(text) {
  const out = new Set();
  for (let at = text.indexOf('.json:'); at >= 0; at = text.indexOf('.json:', at + 1)) {
    const c = mixinConfigOf(text.slice(Math.max(0, at - MAX_MIXIN_WORD), at + '.json:'.length + 1));
    if (c) out.add(c);
  }
  return [...out];
}

/** The one mod the mixin text names as the owner, or null. Twin of CrashClassifier.mixinTextOwner. */
function mixinTextOwner(text, ctx, known) {
  const isOwner = (id, config) => id != null && !VANILLA_IDS.has(id) && !isWrapper(id)
    && (known && known.size > 0 ? known.has(id) : configAgrees(config, id));
  const named = new Set();
  for (const [config, id] of mixinFromMod(text)) {
    if (config == null) continue;
    if (isOwner(id, config)) named.add(id);
  }
  for (const m of text.matchAll(MIXIN_APPLICATION_ID)) {
    const id = m[1].toLowerCase();
    if (!VANILLA_IDS.has(id) && !isWrapper(id) && (!known || known.size === 0 || known.has(id))) named.add(id);
  }
  if (!named.size) {
    for (const config of mixinConfigWords(text)) {
      const id = resolveMixinMod(ctx, config + '.json')
        || (/^[a-z][a-z0-9_-]*\.mixins$/.test(config) ? config.slice(0, -'.mixins'.length) : null);
      if (id && !VANILLA_IDS.has(id) && !isWrapper(id) && known && known.has(id)) named.add(id);
    }
  }
  return named.size === 1 ? [...named][0] : null;
}

/**
 * LL4 #4: a mixin could not attach to the code it expects. The sentence and the step name only the mod the text gives as
 * the owner. A mod the report already blames stays the blamed mod, unless Mixin itself threw: the frames around it only say
 * which code loaded the class. Twin of the Java check.
 */
export function classifyMixinInjection(scanText, ctx, known, fallbackPrimary, thrownByMixin = false) {
  if (!scanText || !MIXIN_INJECTION_TEXT.test(scanText)) return null;
  const owner = mixinTextOwner(String(scanText), ctx, known);
  const hints = [
    say('text.crash.narrator.hint_mixin_inject_backup'),
    owner != null
      ? say('text.crash.narrator.hint_mixin_inject_update', { mod: owner })
      : say('text.crash.narrator.hint_mixin_inject_update_generic'),
  ];
  const details = { mixin_failure: 'injection' };
  if (owner != null) details.mixin_owner = owner;
  const primary = fallbackPrimary != null && (owner == null || !thrownByMixin) ? fallbackPrimary : owner;
  return classification('mod', FK_MOD_LOAD_MIXIN, owner, primary, null, hints, details);
}

function classifyMixinConflict(scanText, ctx, fallbackPrimary) {
  if (!scanText || !String(scanText).trim()) return null;
  const conflictPhrases = [
    'conflict. Skipping',
    ' merged by ',
    ' previously written by ',
    ' was not located in the target class ',
  ];
  const lines = scanText.split(/\r?\n/);
  for (const line of lines) {
    let matched = false;
    let afterPhrase = null;
    for (const phrase of conflictPhrases) {
      const idx = line.indexOf(phrase);
      if (idx >= 0) {
        matched = true;
        afterPhrase = line.slice(idx + phrase.length).trim();
        break;
      }
    }
    if (!matched) continue;
    if (afterPhrase != null) {
      const pkg = afterPhrase.split(/\s+/)[0];
      if (isVanillaPackage(pkg)) continue;
    }
    const configs = extractMixinConfigs(line);
    if (configs.length === 0) continue;
    let configA = configs[0];
    let configB = configs.length > 1 ? configs[1] : null;
    if (line.includes('conflict. Skipping') && configs.length >= 2) {
      configA = configs[0];
      configB = configs[1];
    }
    const primary = resolveMixinMod(ctx, configA);
    const conflictMod = configB != null ? resolveMixinMod(ctx, configB) : null;
    const details = { mixin_config: configA };
    if (configB != null) details.mixin_config_conflict = configB;
    if (conflictMod != null) details.conflict_mod_id = conflictMod;
    const hints = [];
    if (primary != null && conflictMod != null) {
      hints.push(`Update or align mods '${primary}' and '${conflictMod}' — mixin configs conflict.`);
    } else if (primary != null) {
      hints.push(`Update or temporarily remove mod '${primary}' (mixin conflict on ${configA}).`);
    } else {
      hints.push("Two mods' mixins conflict — update both or remove one.");
    }
    return classification(
      'mod',
      FK_MOD_LOAD_MIXIN_CONFLICT,
      primary,
      primary != null ? primary : fallbackPrimary,
      null,
      hints,
      details,
    );
  }
  for (const line of lines) {
    if (!line.includes('conflict. Skipping')) continue;
    const configs = extractMixinConfigs(line);
    if (configs.length < 2) continue;
    const configA = configs[0];
    const configB = configs[1];
    const primary = resolveMixinMod(ctx, configA);
    const conflictMod = resolveMixinMod(ctx, configB);
    const details = {
      mixin_config: configA,
      mixin_config_conflict: configB,
    };
    if (conflictMod != null) details.conflict_mod_id = conflictMod;
    return classification(
      'mod',
      FK_MOD_LOAD_MIXIN_CONFLICT,
      primary,
      primary != null ? primary : fallbackPrimary,
      null,
      [`Mixin configs conflict (${configA} vs ${configB}) — update both mods to versions tested together.`],
      details,
    );
  }
  return null;
}

/** True for a path from a folder of the server: no drive, no start at the root, no step up. */
const insideServer = (path) => !path.includes('..') && !path.startsWith('/') && !path.includes('\\') && !path.includes(':');

export function classifyServerConfig(scanText, fallbackPrimary, known = null) {
  if (!scanText) return null;
  const neoForgeFail = /Failed to (?:recreate|create default) config file\s+(\S+\.toml)\s+of type (\w+) for modid\s+(\S+)/i.exec(scanText);
  if (neoForgeFail) {
    const file = neoForgeFail[1];
    const type = neoForgeFail[2].toUpperCase();
    const id = sanitizeModId(neoForgeFail[3].replace(/[,.]+$/, ''), known);
    const ofId = id != null ? ` of mod '${id}'` : '';
    const inside = insideServer(file);
    return classification(
      'mod',
      FK_MOD_LOAD_CONFIG,
      id,
      id != null ? id : fallbackPrimary,
      null,
      inside ? [
        `Back up the server first. The server could not rewrite the config file ${file}${ofId}.`,
        'Check that the file is not read-only, that the user running the server may write to its folder, and that the disk is not full. Then move the file out of its folder. A new file with the default settings is written at the next start.',
      ] : [
        `Back up the server first. The server could not rewrite a config file${ofId}.`,
        'Read the crash report for the name of the file, and check its permissions and the free disk space.',
      ],
      inside ? { config_file: file, config_path: file, config_type: type } : { config_type: type },
    );
  }
  const serverToml = /ConfigLoadingException:\s*Failed (?:loading|to load) config file\s+(\S+\.toml)\s+of type (\w+) for mod(?:id)?\s+(\S+)/i;
  const m = serverToml.exec(scanText);
  if (!m) return null;
  if (!scanText.includes('ParsingException')
    && !scanText.toLowerCase().includes('com.electronwill.nightconfig')) {
    return null;
  }
  const configFile = m[1];
  const modId = sanitizeModId(m[3].replace(/[,.]+$/, ''), known);
  const configType = m[2].toUpperCase();
  const ofMod = modId != null ? ` of mod '${modId}'` : '';
  // A path that can lead out of the server folder is not shown, and nothing is said about moving it.
  const shown = insideServer(configFile);
  return classification(
    'mod',
    FK_MOD_LOAD_CONFIG,
    modId,
    modId != null ? modId : fallbackPrimary,
    null,
    shown ? [
      `Back up the server first. The server could not read the config file ${configFile}${ofMod}.`,
      'Correct that file, or move it out of its folder. A new file with the default settings is written at the next start.',
    ] : [
      `Back up the server first. The server could not read a config file${ofMod}.`,
      'Read the crash report for the name of the file. If you changed that file, correct it, or put back the copy from before the change.',
    ],
    shown ? { config_file: configFile, config_path: configFile, config_type: configType } : { config_type: configType },
  );
}

function classifyInvalidResourceLocation(scanText, fallbackPrimary, known = null) {
  if (!scanText) return null;
  const pat = /ResourceLocationException:\s*Non \[[a-z0-9\/._-]+\] character in (?:path|namespace) of location:\s*'?([^\s']+)/i;
  const m = pat.exec(scanText);
  if (!m) return null;
  const location = m[1];
  let ns = null;
  const colon = location.indexOf(':');
  if (colon > 0) ns = sanitizeModId(location.slice(0, colon), known);
  if (ns && isVanillaNamespace(ns)) ns = null;
  return classification(
    'mod',
    FK_MOD_LOAD_ASSET,
    ns,
    ns != null ? ns : fallbackPrimary,
    null,
    [
      `A resource path has an illegal character: ${location} — fix the datapack/mod asset name (only a-z 0-9 / . _ -).`,
    ],
    { invalid_location: location },
  );
}

function classifyDuplicateMods(scanText, ctx, fallbackPrimary) {
  if (!scanText || !ctx || !ctx.bootFailed) return null;
  const lower = scanText.toLowerCase();
  if (!lower.includes('found duplicate mods:')) return null;
  if (!lower.includes('earlyloadingexception') && !lower.includes('modloadingexception')) return null;
  if (!lower.includes('duplicate mods')) return null;
  const dupIds = [];
  const dupJars = [];
  const idRe = /Mod ID:\s*'([^']+)'\s+from mod files:\s*\[([^\]]+)\]/gi;
  let m;
  while ((m = idRe.exec(scanText)) !== null) {
    dupIds.push(m[1].trim());
    for (const jar of m[2].split(',')) {
      const j = jar.trim();
      if (j) dupJars.push(j);
    }
  }
  const details = {};
  if (dupIds.length) details.duplicate_mod_ids = dupIds;
  if (dupJars.length) details.duplicate_jars = dupJars;
  const primary = dupIds.length ? sanitizeModId(dupIds[0], installedIdSet(ctx && ctx.mods)) : null;
  const hints = dupJars.length
    ? [
      `Remove duplicate jar(s) from mods/: ${dupJars[0]}${dupJars.length > 1 ? ' (and other listed copies).' : '.'}`,
      'Keep only one jar per mod id, then restart.',
    ]
    : [
      'Remove duplicate mod jars from mods/ (same mod id installed twice).',
      'Keep only one jar per mod id, then restart.',
    ];
  return classification(
    'mod',
    FK_MOD_LOAD_DUPLICATE,
    primary,
    primary != null ? primary : fallbackPrimary,
    null,
    hints,
    details,
  );
}

// True for a provider such as "javafml:47" that comes with the mod loader (or is the loader), so it is never installed.
function isLoaderProvider(provider) {
  const id = String(provider).split(':')[0].toLowerCase();
  return isPlatform(id);
}

/** The name of a dependency as an owner knows it: "Minecraft" for minecraft, the id itself for a mod. */
export function dependencyName(id) {
  return template(`text.crash.platform.${id}`) ?? id;
}

// True for the game, the loader, Java or a provider inside the loader: never a jar in mods/.
function isPlatform(id) {
  return template(`text.crash.platform.${id}`) != null;
}

/** CA-06: language provider mismatch (boot only). */
export function classifyLanguageProviderMismatch(scanText, ctx, fallbackPrimary) {
  if (!scanText || !ctx || !ctx.bootFailed) return null;
  if (!scanText.includes('needs language provider')) return null;
  if (!scanText.includes('We have found')) return null;
  return languageProvider(scanText, ctx, fallbackPrimary);
}

const NEEDS_LANGUAGE_PROVIDER = /Mod File\s+(\S+)\s+needs language provider\s+(\S+)/i;
const WE_HAVE_FOUND = /We have found\s+(.+)/i;

/** The answer for a text that names a missing language provider. */
function languageProvider(scanText, ctx, fallbackPrimary) {
  const details = {};
  const need = NEEDS_LANGUAGE_PROVIDER.exec(scanText);
  let suspect = null;
  if (need) {
    details.mod_file = need[1];
    details.required_provider = need[2].replace(/[,:]+$/, '');
    suspect = sanitizeModId(need[1], installedIdSet(ctx && ctx.mods));
  }
  const found = WE_HAVE_FOUND.exec(scanText);
  if (found) {
    const providers = [];
    const rest = found[1].trim();
    if (!rest.toLowerCase().startsWith('0 ')) {
      for (const part of rest.split(/[,;]/)) {
        const p = part.trim().replace(/\s*language providers?.*$/i, '').trim();
        if (p && !/^\d+$/.test(p)) providers.push(p);
      }
    }
    details.found_providers = providers;
  }
  if (details.required_provider && isLoaderProvider(details.required_provider)) {
    return classification('mod', FK_MOD_LOAD_DEPENDENCY, suspect, suspect != null ? suspect : fallbackPrimary, null, [
      hint('backup_first'),
      hint('provider_platform', { mod: suspect || details.mod_file, provider: details.required_provider }),
    ], details);
  }
  const hints = [
    hint('backup_first'),
    'Install the missing language provider or dependency named in the FML banner.',
  ];
  if (suspect) {
    hints.push(`Suspect mod file points to '${suspect}'. Update that jar or install the provider/library it requires.`);
  }
  if (details.found_providers?.length) {
    hints.push('Found providers listed in the report. Compare them to what the mod declares it needs.');
  }
  return classification(
    'mod',
    FK_MOD_LOAD_DEPENDENCY,
    suspect,
    suspect != null ? suspect : fallbackPrimary,
    null,
    hints,
    details,
  );
}

function classifyFeatureOrderCycle(scanText, fallbackPrimary) {
  if (!scanText) return null;
  const lower = scanText.toLowerCase();
  if (!lower.includes('feature order cycle')
    && !lower.includes('featurecycleexception')
    && !lower.includes('a feature cycle was found')) {
    return null;
  }
  return classification(
    'mod',
    FK_MOD_LOAD_WORLDGEN,
    null,
    fallbackPrimary,
    null,
    [
      'Remove the last-added biome/terrain mod first, then retest boot.',
      'Worldgen feature order cycle — remove or update the conflicting worldgen/biome mods.',
      'Check Cyanide / feature-cycle reports in the log for the exact cycle path.',
    ],
  );
}

function classifyFerriteNeighborTable(scanText, fallbackPrimary) {
  if (!scanText) return null;
  if (!scanText.includes('populateNeighborTable')
    && !scanText.includes('state neighbor table directly')) {
    return null;
  }
  if (!scanText.includes('FerriteCore') && !scanText.toLowerCase().includes('ferritecore')) {
    if (!scanText.includes('malte0811/FerriteCore')) return null;
  }
  return classification(
    'mod',
    FK_MOD_LOAD_COMPAT,
    'ferritecore',
    'ferritecore',
    null,
    [
      'A mod read a block table that FerriteCore removes to save memory. Back up config/ferritecore-mixin.toml, set populateNeighborTable = true, and restart. This uses a little more memory.',
      "Report the crash to FerriteCore as its message asks.",
    ],
  );
}

export function classifyCreateEcosystem(scanText, ctx, fallbackPrimary) {
  if (!scanText || !ctx) return null;
  const gate = ModListGate.fromMods(ctx.mods);
  if (!gate.requiresMod('create')) return null;
  const createVer = modVersion(ctx.mods, 'create');
  const railwaysVer = modVersion(ctx.mods, 'railways');
  let railwaysMismatch = false;
  if (createVer != null && railwaysVer != null) {
    const railwaysBase = railwaysVer.split('-')[0];
    const create6 = createVer.startsWith('6');
    // An unparseable Railways version is unknown, not a mismatch (R13 D12).
    const vs = VersionCompare.compare(railwaysBase, '1.6.10');
    // Railways for 1.21.1 restarted its numbers at 0.3.x, which is the current line for Create 6.0.x.
    railwaysMismatch = create6 ? (vs === 'less' && !railwaysBase.startsWith('0.')) : (vs === 'equal' || vs === 'greater');
    // The installed versions alone never decide a crash. The crash must name Create or Railways code.
    railwaysMismatch = railwaysMismatch && CREATE_OR_RAILWAYS_CODE.test(scanText);
  }
  const missingCreateClass = CREATE_MISSING_CLASS.test(scanText);
  if (!railwaysMismatch && !missingCreateClass) return null;
  const details = { ecosystem: 'create6' };
  if (createVer != null) details.create_version = createVer;
  if (railwaysVer != null) {
    details.railways_version = railwaysVer;
    details.related_mod_id = 'railways';
  }
  details.ecosystem_issue = railwaysMismatch ? 'create_railways_mismatch' : 'create_missing_class';
  const hints = railwaysMismatch
    ? [
      "Update Create Steam 'n' Rails (Railways) to ≥ 1.6.10 for Create 6.x (or align Create major with your Railways build).",
      'Align Create addons to the same Create major version, then restart.',
    ]
    : [
      "Align Create and Create Steam 'n' Rails (Railways) versions. On 1.21.1, Create 6.0.x goes with Railways 0.3.x.",
      'Align Create addons to the same Create major version, then restart.',
    ];
  if (modVersion(ctx.mods, 'flywheel') || /flywheel/i.test(scanText)) {
    hints.push('If a separate Flywheel jar is installed, remove conflicting copies — Create already bundles the matching Flywheel.');
  }
  return classification(
    'mod',
    FK_MOD_LOAD_ECOSYSTEM,
    railwaysMismatch ? 'railways' : 'create',
    'create',
    null,
    hints,
    details,
  );
}

function classifyEpicFightOrAzure(scanText, ctx, fallbackPrimary) {
  if (!scanText || !ctx) return null;
  const gate = ModListGate.fromMods(ctx.mods);
  if (gate.requiresMod('epicfight') && EPICFIGHT_MISSING.test(scanText)) {
    return classification(
      'mod',
      FK_MOD_LOAD_ECOSYSTEM,
      'epicfight',
      'epicfight',
      null,
      ['Epic Fight class missing — update Epic Fight and its addons together.'],
      { ecosystem: 'epicfight' },
    );
  }
  if (gate.requiresMod('azurelib') && AZURELIB_MISSING.test(scanText)) {
    return classification(
      'mod',
      FK_MOD_LOAD_ECOSYSTEM,
      'azurelib',
      'azurelib',
      null,
      ['AzureLib class missing — update AzureLib and mods that depend on it.'],
      { ecosystem: 'azurelib' },
    );
  }
  return null;
}

function classifyKubeJsDatapack(scanText, ctx, fallbackPrimary) {
  if (!scanText || !ctx || !ModListGate.fromMods(ctx.mods).requiresMod('kubejs')) return null;
  if (!scanText.includes('Failed to parse ')
    || !scanText.includes('KubeJS Resource Pack [data]')) {
    return null;
  }
  return classification(
    'mod',
    FK_MOD_LOAD_SCRIPT,
    'kubejs',
    'kubejs',
    null,
    [
      'Fix or remove the broken KubeJS datapack script cited in the log.',
      'Check kubejs/data for invalid JSON or recipes.',
    ],
  );
}

export function classifyUnsupportedClassVersion(scanText, fallbackPrimary) {
  if (!scanText) return null;
  const m = UNSUPPORTED_CLASS_VERSION.exec(scanText);
  if (!m) return javaVersionFromLoader(scanText);
  const className = m[1];
  if (isVanillaPackage(className)) return null;
  const compiledCf = Number.parseInt(m[2], 10);
  const runtimeCf = Number.parseInt(m[3], 10);
  const compiledJava = compiledCf - 44;
  const runtimeJava = runtimeCf - 44;
  const javaMismatch = {
    compiled_java: compiledJava,
    runtime_java: runtimeJava,
    class_name: className,
  };
  const tooNew = isJavaTooNew(compiledJava, runtimeJava);
  const details = {
    class_name: className,
    compiled_java: compiledJava,
    runtime_java: runtimeJava,
    java_mismatch: javaMismatch,
  };
  // A mod built for a Java newer than any Minecraft line uses on this Java: moving the server up is wrong.
  if (tooNew) details.java_too_new = true;
  return classification(
    'loader',
    FK_PLATFORM_MISMATCH,
    null,
    fallbackPrimary,
    null,
    tooNew ? javaTooNewHints(compiledJava) : [
      hint('java_version_1'),
      hint('java_version_2', { needs: String(compiledJava), runs: String(runtimeJava) }),
      hint('java_version_3', { needs: String(compiledJava) }),
    ],
    details,
  );
}

/**
 * A class built for Java 22 or newer met a server on Java 21 or newer. Minecraft before 26.1 runs on Java 21 and
 * 26.1 on Java 25, so "move the server to Java 22" is the wrong answer. Java 25 is left out: a Java 25 class may be a
 * 26.1 mod on a server that should move to Java 25 (LL4 task 15). Twin of CrashClassifier.isJavaTooNew.
 */
function isJavaTooNew(compiledJava, runtimeJava) {
  return compiledJava > 21 && compiledJava !== 25 && runtimeJava >= 21;
}

function javaTooNewHints(compiledJava) {
  return [hint('java_version_1'), hint('java_too_new_2'), hint('java_too_new_3', { needs: String(compiledJava) })];
}

/**
 * The loader's own Java words: its class reader met a class for Java 22 or newer, or it refused an older Java.
 * No class names a mod, so none is blamed. Twin of CrashClassifier.javaVersionFromLoader.
 */
function javaVersionFromLoader(scanText) {
  const asm = ASM_MAJOR_VERSION.exec(scanText);
  if (asm) {
    const compiledJava = Number.parseInt(asm[1], 10) - 44;
    return classification('loader', FK_PLATFORM_MISMATCH, null, null, null, javaTooNewHints(compiledJava),
      { compiled_java: compiledJava, java_too_new: true });
  }
  const req = REQUIRES_NEWER_JAVA.exec(scanText);
  if (req) {
    const hostJava = Number.parseInt(req[1], 10);
    const requiredJava = Number.parseInt(req[2], 10);
    if (hostJava >= requiredJava) return null;
    return classification('loader', FK_PLATFORM_MISMATCH, null, null, null,
      [hint('java_version_1'), hint('java_version_2', { needs: String(requiredJava), runs: String(hostJava) })],
      {
        required_java: requiredJava,
        host_java: hostJava,
        java_mismatch: { compiled_java: requiredJava, runtime_java: hostJava },
      });
  }
  const mod = MODULE_DESCRIPTOR_VERSION.exec(scanText);
  if (mod) {
    const needs = Number.parseInt(mod[1], 10) - 44;
    return classification('loader', FK_PLATFORM_MISMATCH, null, null, null,
      [hint('java_version_module', { needs: String(needs) })],
      { compiled_java: needs, java_mismatch: { compiled_java: needs } });
  }
  return null;
}

function classifyEnvLock(scanText, fallbackPrimary) {
  if (!scanText) return null;
  const m = ENV_LOCK.exec(scanText) || ENV_LOCK_SESSION.exec(scanText);
  if (!m) return null;
  const path = m[1];
  const hints = [
    `Stop other Java/Minecraft instances (and close Explorer previews / antivirus locks) holding: ${path}`,
  ];
  if (/session\.lock/i.test(path)) {
    hints.push('Stop the other server or program that uses this folder, then start again. Back up the world first. Do not delete session.lock unless you are sure nothing else is running.');
  } else {
    hints.push('If the lock persists after all Minecraft/Java processes are closed, reboot once, then start the server.');
  }
  return classification(
    'host_resource',
    FK_ENV_LOCK,
    null,
    fallbackPrimary,
    null,
    hints,
    { locked_path: path },
  );
}

/** CA-02…CA-15 ordered rules (after CA-01, before generic isModLoad). */
export function resolveOomKind(scanText, combined) {
  const blob = `${scanText || ''} ${combined || ''}`.toLowerCase();
  if (blob.includes('outofmemoryerror: metaspace')
    || blob.includes('outofmemoryerror: compressed class space')) {
    return 'metaspace';
  }
  if (blob.includes('direct buffer memory')
    || blob.includes('unable to create new native thread')
    || blob.includes('unable to create native thread')
    || blob.includes('insufficient memory for the java runtime')
    || blob.includes('native memory allocation')) {
    return 'native';
  }
  return 'heap';
}

export function isNativeOom(scanText, combined) {
  const blob = `${scanText || ''} ${combined || ''}`.toLowerCase();
  return blob.includes('insufficient memory for the java runtime')
    || blob.includes('native memory allocation');
}

function hintsDataFile() {
  return [hint('data_file_1'), hint('data_file_2'), hint('data_file_3')];
}

/** The rules of an error of the machine itself, and the short name of their texts. Such a row names no mod. */
export const HOST_FILE_RULES = Object.freeze({
  'crash.host.disk-full': 'disk_full',
  'crash.host.open-files': 'open_files',
  'crash.host.file-access': 'file_access',
});

/** One figure of the Memory line as [MiB, text], preferring the readable one in brackets; null when none. */
function memoryFigure(part) {
  const paren = /\(([^)]*)\)/.exec(part);
  const m = /(\d+(?:\.\d+)?)\s*(bytes|[KMGT]i?B)\b/i.exec(paren ? paren[1] : part);
  if (!m) return null;
  const n = Number(m[1]);
  const u = m[2].toLowerCase();
  const mib = u === 'bytes' ? n / 1048576 : u.startsWith('k') ? n / 1024 : u.startsWith('g') ? n * 1024
    : u.startsWith('t') ? n * 1048576 : n;
  return [mib, `${m[1]} ${m[2]}`];
}

function hintsOom(oomKind, combined, memoryLine) {
  // A heap crash whose report shows the heap well under its limit (used under 80 percent of max) does not get the
  // "raise -Xmx" advice.
  if (oomKind === 'heap' && typeof combined === 'string' && combined.includes('java heap space') && memoryLine) {
    const m = /^\s*(.+?)\s*\/\s*(.+?)\s+up to\s+(.+?)\s*$/.exec(String(memoryLine));
    if (m) {
      const used = memoryFigure(m[1]);
      const max = memoryFigure(m[3]);
      if (used && max && max[0] > 0 && used[0] < 0.8 * max[0]) {
        return [hint('oom_heap_lowuse_1', { used: used[1], max: max[1] }), hint('oom_heap_lowuse_2')];
      }
    }
  }
  if (oomKind === 'metaspace') {
    return [hint('oom_metaspace_1'), hint('oom_metaspace_2'), hint('oom_metaspace_3')];
  }
  if (oomKind === 'native') {
    return [hint('oom_native_1'), hint('oom_native_2'), hint('oom_native_3')];
  }
  return [hint('oom_heap_1'), hint('oom_heap_2'), hint('oom_heap_3')];
}

export function isOom(combined) {
  return combined.includes('outofmemoryerror')
    || combined.includes('java heap space')
    || combined.includes('direct buffer memory')
    || combined.includes('gc overhead limit')
    || combined.includes('unable to create new native thread')
    || combined.includes('unable to create native thread')
    || combined.includes('native memory allocation')
    || combined.includes('insufficient memory for the java runtime');
}

export function isModLoad(combined, failure, exception) {
  if (combined.includes('modloadingcrash')
    || combined.includes('mod loading has failed')
    || combined.includes('modloadingexception')
    || combined.includes('fmlmodloading')
    || combined.includes('mod loading error')) return true;
  if (failure && failure.toLowerCase().includes('mod')) return true;
  return exception && (exception.includes('ModLoading') || exception.includes('ModException'));
}

/** The id as a whole word, so a frame of another mod (chunkyborder) is not read as chunky. */
function hasWord(text, id) {
  const edge = (c) => c === '' || c === '.' || !/[A-Za-z0-9_-]/.test(c);
  for (let at = text.indexOf(id); at >= 0; at = text.indexOf(id, at + 1)) {
    if (edge(text.charAt(at - 1)) && edge(text.charAt(at + id.length))) return true;
  }
  return false;
}

function stallModFrom(crash, primary, stackText, combined, known = null) {
  const existing = sanitizeModId(str(crash, 'stall_mod_id'), known);
  if (existing && PREGEN_STALL_MODS.has(existing)) return existing;
  if (primary && PREGEN_STALL_MODS.has(primary)) return primary;
  // A mod counts only when its frames are on the Server thread. A mention in the text, or a frame of another thread in
  // the dump, does not prove it held the tick (LL4 patch 13).
  const serverStack = stackText ? serverThreadView(stackText).toLowerCase() : '';
  for (const id of PREGEN_STALL_MODS) {
    if (hasWord(serverStack, id)) return id;
  }
  const source = str(crash?.pre_crash?.chunk_gen, 'source');
  if (source) {
    const lower = source.toLowerCase();
    if (lower.includes('squaremap')) return 'squaremap';
    if (lower.includes('bluemap')) return 'bluemap';
    if (lower.includes('chunky')) return 'chunky';
  }
  return null;
}

function suspectModId(modFile, exception, summary, known = null) {
  const fromFile = sanitizeModId(modFile, known);
  if (fromFile) return fromFile;
  const mod = /Mod\s+\(([^)]+)\)/i.exec(exception || '');
  if (mod) return sanitizeModId(mod[1].trim(), known);
  const fml = /mod id\s+['"]?([a-z][\w-]*)['"]?/i.exec(`${exception || ''} ${summary || ''}`);
  if (fml) return sanitizeModId(fml[1].trim(), known);
  return null;
}

const COLLIDER_MIXIN_ADDONS = ['createbigcannons', 'aeronautics', 'sable', 'create_sa', 'createaddition'];

function modVersionOf(mods, id) {
  if (!Array.isArray(mods) || !id) return null;
  for (const m of mods) {
    const mid = m?.id ?? m?.mod_id;
    if (String(mid || '').toLowerCase() === String(id).toLowerCase()) {
      return m?.version ?? m?.mod_version ?? null;
    }
  }
  return null;
}

function hasMod(mods, id) {
  return modVersionOf(mods, id) != null
    || (Array.isArray(mods) && mods.some((m) => String((m?.id ?? m?.mod_id) || '').toLowerCase() === String(id).toLowerCase()));
}

// A version that opens with a bracket is a range, and "a range or newer" is wrong, so it is not read.
// The loader writes a range as "1.0 or above", "1.0 or above, and below 2.0" or "1.0 or above, and 2.0 or below".
const REQUIRES_OR_ABOVE = /Mod\s+(\w+)\s+requires\s+(\w+)\s+([^\s([]\S*?)\s+or above(?:,\s+and\s+(?:below\s+([^\s,]+)|([^\s,]+)\s+or\s+below))?/i;
// Every form the loader writes, read or not. A form that is not read is quoted, and no version advice is given.
const REQUIREMENT = /Mod\s+\w+\s+(?:requires|only supports)\s+\w+\s+(?:any\b|between\s|above\s|below\s|[^\s([]\S*\s+or\s+(?:above|below)\b|\d\S*[ \t]*(?:[\r\n]|$))/gi;
const REQUIREMENT_IDS = /^Mod\s+(\w+)\s+(requires|only supports)\s+(\w+)/i;
const CURRENTLY = /\bCurrently,\s+(\w+)\s+is\s[^\r\n]{1,300}/gi;
const MORE_RANGE = /^,\s+(?:and\b|above\b|below\b|between\b|\S+\s+or\s+(?:above|below)\b)/i;

const REQUIRES_AT = new RegExp(REQUIRES_OR_ABOVE.source, 'iy');

/**
 * What the log says mods need: the pairs (mod, dependency, range) that are read, and the lines with a range that is not
 * read, each with the line that says what the server has of that dependency. A report row holds the messages first and
 * those lines after them, so the line is looked for in the whole text.
 */
function requirements(text) {
  const pairs = [];
  const unread = [];
  const has = new Map();
  for (const c of text.matchAll(CURRENTLY)) {
    const dep = c[1].toLowerCase();
    if (!has.has(dep)) has.set(dep, c[0].trim());
  }
  for (const m of text.matchAll(REQUIREMENT)) {
    REQUIRES_AT.lastIndex = m.index;
    const r = REQUIRES_AT.exec(text);
    if (r && !MORE_RANGE.test(text.slice(m.index + r[0].length, m.index + r[0].length + 120))) {
      const pair = { mod: r[1].toLowerCase(), dependency: r[2].toLowerCase(), version: r[3].replace(/[.,;]+$/, '') };
      if (r[4] != null) pair.below = r[4].replace(/[.,;]+$/, '');
      if (r[5] != null) pair.up_to = r[5].replace(/[.,;]+$/, '');
      if (!pairs.some((p) => p.mod === pair.mod && p.dependency === pair.dependency && rangeKey(p) === rangeKey(pair))) pairs.push(pair);
      continue;
    }
    const [line] = text.slice(m.index, m.index + 600).split(/\r?\n/, 1);
    const ids = REQUIREMENT_IDS.exec(m[0]);
    unread.push({ mod: ids[1].toLowerCase(), dependency: ids[3].toLowerCase(), needed: /^requires$/i.test(ids[2]),
      lines: [line.trim(), has.get(ids[3].toLowerCase())].filter(Boolean) });
  }
  return { pairs, unread };
}

function rangeKey(p) {
  return [p.version, p.below ?? '', p.up_to ?? ''].join(' ');
}

/**
 * A range that is not read: the loader's own lines are quoted, and no version is advised. With pairs that are read, their
 * answer stands and the lines are added to it.
 */
function quotedRequirements(unread, text, ctx, base) {
  const lines = [...new Set(unread.flatMap((u) => u.lines))];
  const requirers = new Map();
  for (const u of unread) requirers.set(u.mod, (requirers.get(u.mod) ?? new Set()).add(u.dependency));
  const hints = base ? [...base.fix_hints] : [hint('backup_first')];
  const add = (h) => { if (!hints.includes(h)) hints.push(h); };
  const change = new Set();
  const putBack = [];
  const platform = [];
  let left = false;
  for (const [mod, deps] of requirers) {
    const clientDep = [...deps].find(isBuiltinClientOnly);
    if (clientDep != null || isBuiltinClientOnly(mod) || scoredClientOnly(ctx?.mods, mod)) {
      add(clientDep != null ? hint('client_only_dependency', { mod, dep: clientDep }) : hint('client_only_mod', { mod }));
      left = true;
      continue;
    }
    const others = [...deps].filter((d) => !isPlatform(d));
    if (others.length < deps.size) platform.push(mod);
    if (others.length) putBack.push(mod);
    others.forEach((d) => change.add(d));
  }
  if (change.size) add(hint('dependency_follow_log', { deps: joinWithAnd([...change]) }));
  if (platform.length) add(hint('dependency_platform_log', { mods: joinWithAnd(platform) }));
  if (!base && putBack.length === 1) add(hint('dependency_put_back', { mod: putBack[0] }));
  else if (!base && putBack.length > 1) add(hint('dependency_put_back_many', { mods: joinWithAnd(putBack) }));
  if (left) add(hint('client_only_keep_on_clients'));
  fabricJarHints(text).forEach(add);
  if (base) {
    // "only supports" is about a mod that is not needed, so next to a need that is read it names nobody.
    const other = unread.some((u) => u.needed && u.mod !== base.primary_mod_id);
    const only = other ? null : base.primary_mod_id;
    return { ...base, primary_mod_id: only, suspect_mod_id: only, fix_hints: hints, details: { ...base.details,
      requiring_mods: [...new Set([...base.details.requiring_mods, ...requirers.keys()])], requirement_lines: lines } };
  }
  const only = requirers.size === 1 ? [...requirers.keys()][0] : null;
  return classification('mod', FK_MOD_LOAD_DEPENDENCY, only, only, null, hints,
    { requiring_mods: [...requirers.keys()], requirement_lines: lines });
}

/** "1.0 or newer", with the upper end when the log states one. */
export function rangeText(p) {
  if (p.below != null) return say('text.crash.range.below', { version: p.version, below: p.below });
  if (p.up_to != null) return say('text.crash.range.up_to', { version: p.version, up_to: p.up_to });
  return say('text.crash.range.lower', { version: p.version });
}

function isBounded(p) {
  return p.below != null || p.up_to != null;
}

// A crash can list several loading failures. A Fabric jar on a NeoForge server gets its own advice.
function fabricJarHints(text) {
  const out = [];
  const re = /([\w.+()[\] -]{1,200}\.jar) is a Fabric mod and cannot be loaded/gi;
  let m;
  while ((m = re.exec(text || ''))) {
    const jar = m[1].trim().split('/').pop();
    const line = hint('fabric_jar', { jar });
    if (!out.includes(line)) out.push(line);
  }
  return out;
}

function joinWithAnd(items) {
  return items.length < 2 ? items.join('') : `${items.slice(0, -1).join(', ')} and ${items[items.length - 1]}`;
}

/**
 * What the log says is installed for a dependency: { version }, with version null for "not installed", or null when
 * there is no state line. The line comes from places 6 and 7 of mod_load_failed in list.log.mod_errors.
 */
function installedState(text, dep) {
  const state = dependencyInstalledState(text, dep);
  if (state == null) return null;
  const word = /\S+/.exec(state);
  return { version: stateMeansNotInstalled(state) || !word ? null : word[0].replace(/[.,;]+$/, '').trim() };
}

/** "alphamod: 2.0 and 3.0, betamod: 4.0": each mod once, with every version it asks for. */
function versionsByMod(group) {
  const byMod = new Map();
  for (const p of group) {
    if (!byMod.has(p.mod)) byMod.set(p.mod, []);
    const asked = isBounded(p) ? rangeText(p) : p.version;
    if (!byMod.get(p.mod).includes(asked)) byMod.get(p.mod).push(asked);
  }
  return [...byMod].map(([mod, versions]) => `${mod}: ${joinWithAnd(versions)}`).join(', ');
}

// Several pairs: one backup step, the mods that leave, then one step per dependency of the mods that stay. The mods
// that leave are decided first, so none of them gets an install step for its other needs.
function classifyDependencyPairs(pairs, text, ctx) {
  const requirers = [...new Set(pairs.map((p) => p.mod))];
  // Client-only mods leave, and so does a mod that needs a client-only mod itself. A mod that needs one of those
  // does not: the log does not prove that the version it asks for would leave too.
  const clientOnly = new Set(requirers.filter((mod) => isBuiltinClientOnly(mod) || scoredClientOnly(ctx?.mods, mod)));
  const leaving = new Set(clientOnly);
  for (const p of pairs) if (isBuiltinClientOnly(p.dependency)) leaving.add(p.mod);
  const hints = [hint('backup_first')];
  // One reason per mod that leaves, in the order of the log: a client-only need first.
  const byClientDep = new Map();
  const told = new Set();
  for (const p of pairs) {
    if (isBuiltinClientOnly(p.dependency) && !told.has(p.mod)) {
      told.add(p.mod);
      if (!byClientDep.has(p.dependency)) byClientDep.set(p.dependency, []);
      byClientDep.get(p.dependency).push(p.mod);
    }
  }
  for (const [dep, mods] of byClientDep) {
    hints.push(mods.length > 1
      ? hint('client_only_dependency_many', { mods: joinWithAnd(mods), dep })
      : hint('client_only_dependency', { mod: mods[0], dep }));
  }
  for (const mod of requirers) {
    if (clientOnly.has(mod) && !told.has(mod)) {
      told.add(mod);
      hints.push(hint('client_only_mod', { mod }));
    }
  }
  // The steps of the mods that stay, one per dependency that stays. The game, the loader and Java are never
  // installed as a mod.
  const byDep = new Map();
  for (const p of pairs) {
    if (leaving.has(p.mod) || leaving.has(p.dependency)) continue;
    if (!byDep.has(p.dependency)) byDep.set(p.dependency, []);
    byDep.get(p.dependency).push(p);
  }
  const putBack = new Set();
  for (const [dep, group] of byDep) {
    if (isPlatform(dep)) {
      const byVersion = new Map();
      for (const p of group) {
        const range = rangeText(p);
        if (!byVersion.has(range)) byVersion.set(range, new Set());
        byVersion.get(range).add(p.mod);
      }
      for (const [range, set] of byVersion) {
        const mods = [...set];
        hints.push(mods.length > 1
          ? hint('dependency_platform_many', { mods: joinWithAnd(mods), platform: dependencyName(dep), range })
          : hint('dependency_platform', { mod: mods[0], platform: dependencyName(dep), range }));
      }
      continue;
    }
    for (const p of group) putBack.add(p.mod);
    const version = group[0].version;
    const state = installedState(text, dep);
    if (!group.every((p) => rangeKey(p) === rangeKey(group[0]))) {
      hints.push(hint('dependency_install_versions', { dep, list: versionsByMod(group) }));
    } else if (isBounded(group[0])) hints.push(rangeHint(dep, group[0], state));
    else if (!state) hints.push(hint('dependency_install', { dep, version }));
    else if (state.version == null) hints.push(hint('dependency_add', { dep, version }));
    else hints.push(hint('dependency_update', { dep, version, has: state.version }));
  }
  if (putBack.size === 1) hints.push(hint('dependency_put_back', { mod: [...putBack][0] }));
  else if (putBack.size > 1) hints.push(hint('dependency_put_back_many', { mods: joinWithAnd([...putBack]) }));
  if (leaving.size) hints.push(hint('client_only_keep_on_clients'));
  hints.push(...fabricJarHints(text));
  // One mod with several needs is the mod that failed. Several mods name none.
  const only = requirers.length === 1 ? requirers[0] : null;
  return classification('mod', FK_MOD_LOAD_DEPENDENCY, only, only, null, hints, {
    requiring_mods: requirers,
    dependency_pairs: pairs.map((p) => {
      const row = { mod: p.mod, dependency: p.dependency, version: p.version };
      if (isBounded(p)) row.range = rangeText(p);
      const state = installedState(text, p.dependency);
      return state ? { ...row, installed_version: state.version } : row;
    }),
  });
}

/** One step for a range with an upper end: the server may have a version that is too old or too new. */
function rangeHint(dep, pair, state) {
  return state?.version
    ? hint('dependency_range_has', { dep, range: rangeText(pair), has: state.version })
    : hint('dependency_range', { dep, range: rangeText(pair) });
}

/** "Mod X requires Y 1.3 or above. Currently, Y is not installed": add or update Y, do not remove X. */
export function classifyMissingDependency(text, fallbackPrimary, ctx = null) {
  const { pairs, unread } = requirements(String(text || ''));
  if (!pairs.length) return unread.length ? quotedRequirements(unread, text, ctx, null) : null;
  if (unread.length) return quotedRequirements(unread, text, ctx, classifyDependencyPairs(pairs, text, ctx));
  // The log lists pairs (mod, missing dependency, version). They are never merged: a pair keeps its own version,
  // and every pair is decided for itself (review of LL4 task 9, round 2).
  if (pairs.length > 1) return classifyDependencyPairs(pairs, text, ctx);
  const [pair] = pairs;
  const modId = pair.mod;
  const dep = pair.dependency;
  const minVersion = pair.version;
  const details = { missing_mod_id: dep, min_version: minVersion };
  if (isBounded(pair)) details.range = rangeText(pair);
  const state = installedState(text, dep);
  if (state) details.installed_version = state.version;
  // A client-only dependency, or a failing mod that is client-only (on the list, or scored likely_removable by the
  // mod-side scorer), is never installed on a server: the fix is to remove the failing mod.
  const depClientOnly = isBuiltinClientOnly(dep);
  const scored = Array.isArray(ctx?.mods)
    && ctx.mods.some((m) => String((m?.id ?? m?.mod_id) || '').toLowerCase() === modId && m?.side_score === 'likely_removable');
  if (depClientOnly || isBuiltinClientOnly(modId) || scored) {
    details.client_only = depClientOnly ? 'dependency' : 'mod';
    const hints = [
      hint('backup_first'),
      depClientOnly ? hint('client_only_dependency', { mod: modId, dep }) : hint('client_only_mod', { mod: modId }),
      hint('client_only_keep_on_clients'),
      ...fabricJarHints(text),
    ];
    return classification('mod', FK_MOD_LOAD_DEPENDENCY, modId, modId, null, hints, details);
  }
  const known = 'installed_version' in details;
  const who = `the ${modId} version`;
  const hints = isPlatform(dep)
    ? [hint('dependency_platform', { mod: modId, platform: dependencyName(dep), range: rangeText(pair) })]
    : isBounded(pair)
    ? [rangeHint(dep, pair, state), `Or put back ${who} that worked before.`]
    : !known
    ? [
      `Install or update ${dep} to ${minVersion} or newer, then restart.`,
      `Or put back ${who} that worked before.`,
    ]
    : details.installed_version
    ? [
      `Update ${dep} to ${minVersion} or newer (the server has ${details.installed_version}), then restart.`,
      `Or put back ${who} that worked before.`,
    ]
    : [
      `Install ${dep} ${minVersion} or newer in mods/, then restart.`,
      `Or put back the ${modId} version that worked before, or remove ${modId}.`,
    ];
  hints.unshift(hint('backup_first'));
  hints.push(...fabricJarHints(text));
  return classification('mod', FK_MOD_LOAD_DEPENDENCY, modId, modId, null, hints, details);
}

// A frame line may start with a layer name that holds a space, such as "LAYER PLUGIN/alpha@4/com.x.Y.z(".
const STACK_FRAME = /\bat\s+(?:[A-Z]+(?: [A-Z]+)*\/)?(\S+?)\(/g;

/** True when a mod is linked to the crash or the stack holds a frame outside the framework prefixes. The loader rule fires only when this is false (LL4 patch 11). */
export function hasModFrame(scanText, primary, crash = null) {
  if (primary) return true;
  // A parsed crash report keeps its frames in stack_frames (method, source, mod_id), not as "at x(" lines.
  if (Array.isArray(crash?.stack_frames)) {
    for (const f of crash.stack_frames) {
      const id = String(f?.mod_id || '').toLowerCase();
      if (id && !VANILLA_IDS.has(id)) return true;
      const cls = classPart(String(f?.method || ''));
      if (cls.indexOf('.') > 0 && !isFramework(cls)) return true;
    }
  }
  if (!scanText) return false;
  for (const m of String(scanText).matchAll(STACK_FRAME)) {
    const cls = classPart(m[1]);
    // A real frame names a class in a package. Prose such as "at startup(foo)" has no dot.
    if (cls.indexOf('.') > 0 && !isFramework(cls)) return true;
  }
  return false;
}
// The line shape is the rulebook list list.crash.client_class_lines. Each item is 'regex-exact <pattern>': case-sensitive,
// read one line at a time (the engine adds the m and g flags), the mod id in group 1, 200 characters at most.
export const CLIENT_CLASS_LIST = 'list.crash.client_class_lines';
const MAX_CLIENT_PATTERN = 200;
let clientClassLines = [];

function readClientClassLines(lists) {
  const items = lists && Array.isArray(lists[CLIENT_CLASS_LIST]) ? lists[CLIENT_CLASS_LIST] : null;
  // A missing or empty list keeps what is loaded, same as the Java side.
  if (!items || !items.length) return;
  const out = [];
  for (const item of items) {
    const text = String(item);
    const cut = text.indexOf(' ');
    const kind = cut < 0 ? text : text.slice(0, cut);
    const pattern = cut < 0 ? '' : text.slice(cut + 1);
    let re = null;
    if (pattern && kind === 'regex-exact' && pattern.length <= MAX_CLIENT_PATTERN) {
      try {
        re = new RegExp(pattern, 'gm');
        if (new RegExp(`${re.source}|`).exec('').length < 2) re = null;
      } catch {
        re = null;
      }
    }
    if (!re) { console.warn(`${CLIENT_CLASS_LIST}: '${text}' is not a usable item, so it is skipped.`); continue; }
    out.push(re);
  }
  clientClassLines = out;
}

/** Points the client-class check at the lists of the rulebook this run uses. */
export function useClientClassLines(lists) {
  readClientClassLines(lists);
}

// The built-in rulebook is the default, so the check works before any run has chosen a book.
try {
  const builtin = await loadBuiltinBundle();
  readClientClassLines(builtin && builtin.lists ? builtin.lists : null);
} catch {
  // No bundle next to the page: the check finds nothing until useClientClassLines is given lists.
}

/**
 * Mod ids from the report's failure detail ("id: text" lines) whose error text names a Minecraft client class.
 * Two or more means several client-only mods sit on the server. Twin of Java clientClassFailingMods.
 */
export function clientClassFailingMods(scanText) {
  const out = [];
  if (scanText == null) return out;
  for (const re of clientClassLines) {
    for (const m of String(scanText).matchAll(re)) {
      if (!out.includes(m[1])) out.push(m[1]);
    }
  }
  return out;
}

const THROWN_LINE = /^\s*(?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*(?:Exception|Error)\b/;

/** True when a line of the text names a client class, as the failure line of a mod would. */
export function namesClientClass(text) {
  return String(text).split('\n').some((line) => clientClassFailingMods(`x: ${line.trim()}`).length > 0);
}

/**
 * True when the text about the decided mod shows another failure than the client class, so the client class is of something
 * else: the loader's own words about it state another exception, or the fatal log entries about it name no client class.
 */
function clientClassElsewhere(crash, mod) {
  const log = str(crash, 'source') === 'latest_log';
  const from = log ? fatalText(str(crash, 'log_excerpt')) : str(crash, 'loader_said');
  const said = bulletText(from, mod);
  if (said !== '' && said.split('\n').some((l) => THROWN_LINE.test(l))) return !namesClientClass(said);
  if (!log) return false;
  const about = fatalEntryTexts(str(crash, 'log_excerpt'))
    .filter((e) => e.toLowerCase().includes(`transformer/${mod}@`) || bulletText(e, mod) !== '');
  return about.length > 0 && !about.some(namesClientClass);
}

function scoredClientOnly(mods, modId) {
  if (!Array.isArray(mods) || !modId) return false;
  return mods.some((m) => String((m?.id ?? m?.mod_id) || '').toLowerCase() === String(modId).toLowerCase()
    && m?.side_score === 'likely_removable');
}

/**
 * The answer for crash.mod.client-on-server if it wins. The rule decides whether the crash is this kind; this only
 * names the mod and words the fix. The mod is the parsed primary mod, else the first mod whose own failure line names a
 * client class. A package word of a frame names none. No mod found means no candidate. Twin of Java
 * CrashClassifier.classifyClientOnServer.
 */
export function classifyClientOnServer(scanText, ctx, primary) {
  let mod = primary || null;
  const mods = ctx?.mods;
  const failing = clientClassFailingMods(scanText);
  if (mod == null && failing.length > 0) mod = failing[0];
  if (mod == null) return null;
  const hints = [];
  // Java keeps details null unless two or more mods are confirmed client-only.
  let details = null;
  // Only mods the lists or the side scorer confirm as client-only go in the flat "remove" list. A server mod
  // with a dist bug fails with the same line, so the rest get the hedged sentence.
  const clientOnly = (id) => isBuiltinClientOnly(id) || scoredClientOnly(mods, id);
  const confirmed = failing.filter(clientOnly);
  const step = (id) => (clientOnly(id) ? hint('client_only_mod', { mod: id }) : say('text.crash.client_on_server.fix', { mod: id }));
  hints.push(hint('backup_first'));
  if (confirmed.length >= 2) {
    details = { client_only_mods: [...confirmed] };
    hints.push(hint('client_only_mods', { mods: confirmed.join(', ') }));
    hints.push(hint('client_only_keep_on_clients'));
    for (const id of failing) if (!confirmed.includes(id)) hints.push(step(id));
  } else {
    const ids = (!primary || failing.includes(mod)) ? [mod, ...failing.filter((id) => id !== mod)] : [mod];
    if (clientOnly(mod)) details = { client_only: 'mod' };
    for (const id of ids) hints.push(step(id));
    if (ids.some(clientOnly)) hints.push(hint('client_only_keep_on_clients'));
  }
  return classification('mod', FK_MOD_CLIENT_ON_SERVER, mod, mod, null, hints, details);
}

const BAD_JAR = /zip|corrupt|invalid cen|end header/;

/** True when one text of the error names a jar file and says it cannot be read. The jar in a stack frame is no such proof. */
function namesABadJar(crash) {
  return ['exception', 'root_exception', 'failure_message'].some((key) => {
    const text = String(str(crash, key) ?? '').toLowerCase();
    return text.includes('.jar') && BAD_JAR.test(text);
  });
}

function hintsMod(suspect, combined, details = {}, ctx = null, scanText = '', crash = null) {
  const hints = [];
  const createContraption = details?.create_issue === CREATE_ISSUE_CONTRAPTION;
  const createVer = ctx ? (modVersion(ctx.mods, 'create') || modVersionOf(ctx.mods, 'create')) : null;
  const nullAxis = createContraption && details?.collider_null_axis === true;
  if (suspect === 'create') {
    if (nullAxis) {
      if (createVer && String(createVer).startsWith('6.0.10')) {
        hints.push(hint('mod_create_null_axis_cause'));
        hints.push(hint('mod_create_null_axis_fix'));
      } else {
        hints.push(hint('mod_create_null_axis_other'));
      }
    } else if (createContraption) {
      hints.push(hint('mod_create_contraption_break'));
      hints.push(hint('mod_create_contraption_reduce'));
      if (createVer && String(createVer).startsWith('6.0.10')) {
        hints.push(hint('mod_create_contraption_known_npe'));
      } else {
        hints.push(hint('mod_create_contraption_update'));
      }
      const addons = COLLIDER_MIXIN_ADDONS.filter((id) => hasMod(ctx?.mods, id));
      if (addons.length) {
        hints.push(hint('mod_create_contraption_addons', { addons: addons.join(', ') }));
      }
    } else {
      const outdated = !!details?.modrinth_outdated;
      if (outdated || (createVer && String(createVer).startsWith('6.0.10'))) {
        hints.push(hint('mod_create_update_matching'));
      } else {
        hints.push(hint('mod_create_inspect'));
      }
      hints.push(hint('mod_create_restart'));
      const blob = `${scanText || ''} ${combined || ''}`.toLowerCase();
      if (blob.includes('flywheel')) {
        hints.push(hint('mod_create_flywheel'));
      }
    }
  } else if (suspect) {
    hints.push(hint('mod_update_or_remove', { mod: suspect }));
    if (namesABadJar(crash)) {
      hints.push(hint('mod_redownload_jar'));
    }
  } else {
    hints.push(hint('mod_open_report'));
    hints.push(hint('mod_update_or_remove_suspect'));
  }
  if (combined && combined.includes('mixin') && !createContraption) {
    hints.push(hint('mod_mixin_pair'));
  }
  return hints;
}

export function detectCreateIssue(scanText) {
  if (!scanText || !String(scanText).trim()) return null;
  if (CREATE_CONTRAPTION_EVIDENCE.test(String(scanText))) return CREATE_ISSUE_CONTRAPTION;
  return null;
}

function exceptionClassFrom(exception, scanText) {
  if (exception && String(exception).trim()) {
    const first = String(exception).trim();
    const colon = first.indexOf(':');
    const head = colon > 0 ? first.slice(0, colon).trim() : first;
    if (head.includes('.') && (head.endsWith('Exception') || head.endsWith('Error'))) {
      return head;
    }
    const m = EXCEPTION_CLASS.exec(exception);
    if (m) return m[1];
  }
  if (scanText) {
    const m = EXCEPTION_CLASS.exec(scanText);
    if (m) return m[1];
  }
  return null;
}

function enrichModRuntimeDetails(scanText, linkedMod, exception) {
  const details = {};
  const exClass = exceptionClassFrom(exception, scanText);
  if (exClass) details.exception_class = exClass;
  if (String(linkedMod || '').toLowerCase() === 'create') {
    const issue = detectCreateIssue(scanText);
    if (issue) details.create_issue = issue;
    if (CREATE_NULL_AXIS.test(String(scanText || ''))) details.collider_null_axis = true;
    const hot = CREATE_HOT_FRAME.exec(scanText || '');
    if (hot) details.hot_frame = `${hot[1]}.${hot[2]}`;
  }
  return details;
}

function hintsWatchdogPregen(stallMod) {
  return [
    hint('watchdog_pregen_1'),
    hint('watchdog_pregen_2', { mod: stallMod }),
    hint('watchdog_pregen_3'),
  ];
}

function hintsWatchdog() {
  return [
    hint('watchdog_1'),
    hint('watchdog_2'),
    hint('watchdog_3'),
  ];
}

function hintsNbt() {
  return [
    'Stop the server and copy the whole world folder. Then find the file name in the lines around the error. If it is a region file (.mca), restore that file from a backup. If it is under playerdata, restore only that player\'s file. If it is level.dat, use level.dat_old.',
    'If you have no backup, removing a bad region file makes the game rebuild that area, and builds in it are lost.',
    'Check disk health; ZLIB/EOF errors often mean incomplete writes.',
  ];
}

function hintsLoader() {
  return [
    'Look at the lines just above the crash in latest.log.',
    'Note what changed last, such as a new mod, an update, or a config edit.',
    'Back up the server first. Then undo the most recent change and start the server again.',
  ];
}

function hintsUnknown() {
  return [
    'Read the full crash report under crash-reports/ for the root exception.',
    "Search the mod id or exception online or in your pack's issue tracker.",
    'Acknowledge after review if the crash is historical and already resolved.',
  ];
}

export const SIGNAL_MIXIN_SINGLE_CONFIG = 'crash.mixin.single-config';
export const SIGNAL_MIXIN_CONFLICT_LINE = 'crash.mixin.conflict-line';
export const SIGNAL_CREATE_RAILWAYS_MISMATCH = 'crash.ecosystem.create-railways-mismatch';

const MIXIN_CLEAR_TEXT = /mixininitialisationerror|error initialising mixin config/i;

/** The six crash fields joined with single spaces and lower-cased. The rulebook fact crash.text.combined is this text. */
export function combinedText(crash) {
  return [str(crash, 'exception'), str(crash, 'mod_file'), str(crash, 'summary'),
    str(crash, 'description'), str(crash, 'failure_message'), str(crash, 'root_exception')]
    .map((v) => (v == null ? '' : String(v))).join(' ').toLowerCase();
}

function isBlankOrWatchdogException(exception) {
  if (exception == null || !String(exception).trim()) return true;
  const lower = String(exception).toLowerCase();
  return lower.includes('serverhangwatchdog')
    || lower.includes('single server tick took')
    || lower.includes('watching server')
    || lower.includes('watchdog');
}

/**
 * True when the crash is a watchdog stop: the watchdog's own words in the six crash fields,
 * ServerHangWatchdog in exception/root_exception, or watchdog words in log_excerpt when exception
 * is blank or already watchdog-related. Twin of CrashClassifier.isWatchdog.
 */
export function isWatchdog(crash) {
  const combined = combinedText(crash);
  if (combined.includes('serverhangwatchdog') || combined.includes('single server tick took')
    || combined.includes('watching server')) return true;
  const exception = str(crash, 'exception');
  const root = str(crash, 'root_exception');
  if ((exception != null && String(exception).includes('ServerHangWatchdog'))
    || (root != null && String(root).includes('ServerHangWatchdog'))) return true;
  if (isBlankOrWatchdogException(exception)) {
    const excerpt = str(crash, 'log_excerpt');
    if (excerpt != null) {
      const lower = String(excerpt).toLowerCase();
      return lower.includes('serverhangwatchdog') || lower.includes('single server tick took');
    }
  }
  return false;
}

/** True when the startup profile says the server never finished booting. Same answer as the Java isBootFailed. */
export function isBootFailed(optional) {
  const profile = optional?.startup_profile;
  if (!profile || typeof profile !== 'object') return false;
  const status = profile.status == null ? null : String(profile.status);
  if (status === 'ok' || status === 'warnings' || status === 'unknown') return false;
  if (status === 'failed') return true;
  if (profile.done_at != null && String(profile.done_at).trim() !== '') return false;
  if (profile.reached_done === true) return false;
  return true;
}

/** Checks that already said once that they could not read a crash. */
const SENSE_FAILURES_LOGGED = new Set();

/**
 * Runs one check. A check that throws on an odd crash row gives no answer, and the first time each check
 * fails it is said once, so a broken check does not go unseen. Twin of the Java CrashClassifier.check.
 */
export function check(name, body) {
  try {
    return body();
  } catch (e) {
    if (!SENSE_FAILURES_LOGGED.has(name)) {
      SENSE_FAILURES_LOGGED.add(name);
      console.warn(`The crash check "${name}" could not read a crash (${e?.name}). The rules get no answer from that check for it.`);
    }
    return null;
  }
}

/**
 * True when the reader that made the row already decided whether the text proves a mod: the log reader always does, and
 * the report parser says so when several mods are in the way. No later check names a mod from its frames then.
 */
function ownerDecided(crash) {
  return str(crash, 'source') === 'latest_log' || crash?.owner_unclear === true;
}

/** True when the loader's own lines name two or more failed mods. None of them is the one that failed. */
function severalFailed(crash) {
  return Array.isArray(crash?.failed_mods) && crash.failed_mods.length > 1;
}

/**
 * The mod a row suspects: the mod its reader decided, if it decided one. Only a row with no decided owner takes a mod that a
 * Mod File line or the text states. Twin of CrashClassifier.statedSuspect.
 */
function statedSuspect(crash, decidedId, modFile, knownIds) {
  if (decidedId != null) return decidedId;
  if (severalFailed(crash) || crash?.owner_unclear === true) return null;
  return sanitizeModId(suspectModId(modFile, str(crash, 'exception'), str(crash, 'summary'), knownIds), knownIds);
}

const TEXT_OWNER_KINDS = new Set([FK_MOD_LOAD_MIXIN, FK_MOD_LOAD_MIXIN_CONFLICT, FK_MOD_LOAD_CONFIG, FK_MOD_LOAD_ASSET,
  FK_MOD_LOAD_WORLDGEN, FK_MOD_LOAD_COMPAT, FK_MOD_LOAD_ECOSYSTEM, FK_MOD_LOAD_SCRIPT, FK_MOD_LOAD_FAILED, FK_MOD_RUNTIME]);

/** With two or more failed mods the list is the answer, so an answer about one of them names none. */
export function listedKind(crash, kind) {
  return severalFailed(crash) && TEXT_OWNER_KINDS.has(kind);
}

/**
 * A mixin answer for the row. Null when the mixin line is about another mod than the one that threw, and Mixin did not throw:
 * it is not this failure. When Mixin threw, the mod of a frame only loaded the class, so the text alone names.
 */
function mixinAnswer(c, decidedId, thrownByMixin, textOwner) {
  if (c && thrownByMixin && c.suspect_mod_id == null) {
    const owner = textOwner();
    return { ...c, suspect_mod_id: owner, primary_mod_id: owner };
  }
  if (!c || decidedId == null || thrownByMixin) return c;
  const config = c.details?.mixin_config;
  const other = c.suspect_mod_id != null ? c.suspect_mod_id !== decidedId
    : config != null && !configAgrees(String(config).toLowerCase(), decidedId);
  return other ? null : c;
}

const MIXIN_RULES = ['crash.mod.load-mixin', 'crash.mod.load-mixin-conflict', 'crash.mod.mixin-injection-failed'];

/**
 * The one other mod whose mixin the loader itself reports for the failed mod, or null: the single "from mod X" in the loader's
 * words about that mod (its bullet in a log, the one loading issue of a report). No stack is read.
 */
function loaderMixinOwner(crash, decidedId, known) {
  if (decidedId == null || !known) return null;
  let said;
  if (str(crash, 'source') === 'latest_log') said = bulletText(str(crash, 'log_excerpt'), decidedId);
  else {
    const failure = str(crash, 'failure_message') || '';
    said = failure.includes('\n') || !failure.includes(`(${decidedId})`) ? '' : `${failure}\n${str(crash, 'failure_detail') || ''}`;
  }
  const ids = fromModIds(said, known);
  return ids.size === 1 && !ids.has(decidedId) && (MIXIN_INJECTION_TEXT.test(said) || MIXIN_CLEAR_TEXT.test(said)) ? [...ids][0] : null;
}

/** The installed mods of every "config.json:Class from mod X" in the text. */
function fromModIds(text, known) {
  const ids = new Set();
  for (const [config, id] of mixinFromMod(String(text ?? ''))) {
    if (config != null && id != null && !VANILLA_IDS.has(id) && !isWrapper(id) && known.has(id)) ids.add(id);
  }
  return ids;
}

function namedBy(c, owner) {
  return !c || owner == null ? c : { ...c, suspect_mod_id: owner, primary_mod_id: owner };
}

function unnamed(c) {
  const details = { ...c.details };
  delete details.mixin_owner;
  delete details.conflict_mod_id;
  return { ...c, suspect_mod_id: null, primary_mod_id: null, stall_mod_id: null, details,
    fix_hints: [say('text.crash.narrator.hint_mod_listed_one_by_one')] };
}

/**
 * Runs the extraction checks once and keeps their answers. It never picks a kind: the kind rules do that.
 * Same shape as the Java CrashClassifier.sense.
 *
 * @param {object} crash
 * @param {{ mods?: object[], mixinIndex?: object, bootFailed?: boolean }} [ctx]
 */
export function senseCrash(crash, ctx) {
  const context = normalizeContext(ctx);
  const combined = combinedText(crash);
  const stackText = stackBlob(crash);
  const scanText = buildScanText(crash, stackText);
  const knownIds = check('installed mod ids', () => installedIdSet(context.mods));
  const api = check('api-mismatch', () => linkMismatch(crash));
  const decidedId = sanitizeModId(str(crash, 'primary_mod_id'), knownIds) || (api && api.mod) || null;
  // A frame with no id needs the jar class index, which DR does not have, so no later check names a mod from a frame.
  const decided = ownerDecided(crash) || str(crash, 'first_class') != null;
  const primary = decidedId;
  const cands = {};
  const signals = [];

  cands['crash.world.nbt-corrupt'] = classification('host_resource', FK_WORLD_NBT_CORRUPT, null, primary, null, hintsNbt());
  // A gzip read through NbtIo can be inside a mod or datapack jar, so no region file and no mod is named.
  cands['crash.world.data-file-corrupt'] = classification(
    'host_resource', FK_UNKNOWN, null, null, null, hintsDataFile(), { narrator_rule: 'crash.world.data-file-corrupt' });

  for (const [id, name] of Object.entries(HOST_FILE_RULES)) {
    cands[id] = classification('host_resource', FK_HOST_RESOURCE, null, null, null,
      [1, 2, 3].map((n) => hint(`${name}_${n}`)), { narrator_rule: id });
  }

  const stall = stallModFrom(crash, primary, stackText, combined, knownIds);
  const watchdogDetails = crash?.shutdown_hang === true ? { shutdown_hang: true } : {};
  cands['crash.watchdog.fired'] = classification('host_resource', FK_WATCHDOG, primary, primary, null, hintsWatchdog(), watchdogDetails);
  if (stall) {
    cands['crash.watchdog.pregen'] = classification(
      'host_resource', FK_WATCHDOG_PREGEN, stall, primary, stall, hintsWatchdogPregen(stall), { ...watchdogDetails });
  }

  const oom = isOom(combined) || isNativeOom(scanText, combined);
  if (oom) {
    const oomKind = resolveOomKind(scanText, combined);
    cands['crash.host.resource'] = classification(
      'host_resource', FK_HOST_RESOURCE, null, null, null, hintsOom(oomKind, combined, crash?.memory_line), { oom_kind: oomKind });
  }

  const modFile = str(crash, 'mod_file');
  const failure = str(crash, 'failure_message');
  const exception = str(crash, 'exception');
  const summary = str(crash, 'summary');
  // Each check runs on its own: one that throws on an odd crash row gives the rules no answer for that
  // check only, and says so once. Twin of the Java CrashClassifier.check calls.
  const loaderOwner = check('loader-mixin', () => loaderMixinOwner(crash, decidedId, knownIds));
  const byMixin = loaderOwner != null || crash?.thrown_by_mixin === true;
  const textOwner = () => mixinTextOwner(String(scanText || ''), context, knownIds);
  const init = check('mixin', () => classifyMixinInit(scanText, context, primary));
  const mixin = namedBy(check('mixin', () => mixinAnswer(init, primary, byMixin, textOwner)), loaderOwner);
  cands['crash.mod.load-mixin'] = mixin;
  if (mixin && !MIXIN_CLEAR_TEXT.test(scanText)) signals.push(SIGNAL_MIXIN_SINGLE_CONFIG);
  const clash = check('mixin-conflict', () => classifyMixinConflict(scanText, context, primary));
  const conflict = namedBy(check('mixin-conflict', () => mixinAnswer(clash, primary, byMixin, textOwner)), loaderOwner);
  cands['crash.mod.load-mixin-conflict'] = conflict;
  const inject = check('mixin-injection', () => classifyMixinInjection(scanText, context, knownIds, primary, byMixin));
  cands['crash.mod.mixin-injection-failed'] = namedBy(
    check('mixin-injection', () => mixinAnswer(inject, primary, byMixin, textOwner)), loaderOwner);
  // A mixin text that is about other mods is not this failure, so its kind may not win without an answer.
  const others = primary != null && !byMixin && knownIds != null && check('mixin-others', () => {
    const ids = fromModIds(scanText, knownIds);
    return ids.size > 0 && !ids.has(primary);
  }) === true;
  if (others) for (const id of MIXIN_RULES) delete cands[id];
  const lost = others || (init && !mixin) || (clash && !conflict) || (inject && !cands['crash.mod.mixin-injection-failed']);
  const dropped = new Set(lost ? MIXIN_RULES.filter((id) => !cands[id]) : []);
  // A report of a physical client says nothing about a server.
  if (crash?.client_report === true
    || (primary != null && check('client-elsewhere', () => clientClassElsewhere(crash, primary)) === true)) {
    dropped.add('crash.mod.client-on-server');
  }
  if (conflict) signals.push(SIGNAL_MIXIN_CONFLICT_LINE);
  cands['crash.mod.load-config'] = check('config', () => classifyServerConfig(scanText, primary, knownIds));
  cands['crash.mod.load-asset'] = check('asset', () => classifyInvalidResourceLocation(scanText, primary, knownIds));
  cands['crash.mod.load-duplicate'] = check('duplicate', () => classifyDuplicateMods(scanText, context, primary));
  cands['crash.mod.load-provider-mismatch'] = check('provider-mismatch',
    () => classifyLanguageProviderMismatch(scanText, context, primary));
  cands['crash.mod.load-worldgen'] = check('worldgen', () => classifyFeatureOrderCycle(scanText, primary));
  cands['crash.mod.load-compat'] = check('compat', () => classifyFerriteNeighborTable(scanText, primary));
  const create = check('create', () => classifyCreateEcosystem(scanText, context, primary));
  cands['crash.mod.load-ecosystem'] = create || check('epicfight', () => classifyEpicFightOrAzure(scanText, context, primary));
  if (create?.details?.ecosystem_issue === 'create_railways_mismatch') signals.push(SIGNAL_CREATE_RAILWAYS_MISMATCH);
  cands['crash.mod.load-kubejs-datapack'] = check('kubejs-datapack', () => classifyKubeJsDatapack(scanText, context, primary));
  cands['crash.mod.client-on-server'] = check('client-on-server', () => classifyClientOnServer(failureText(crash), context, primary));
  if (scanText && scanText.includes('KotlinLanguageLoader')) {
    cands['crash.mod.kotlin-missing-library'] = classification('mod', FK_MOD_LOAD_DEPENDENCY, 'kotlinforforge', 'kotlinforforge', null,
      [hint('kotlin_backup'), hint('kotlin_reinstall')], { narrator_rule: 'crash.mod.kotlin-missing-library' });
  }
  cands['crash.platform.mismatch'] = check('platform', () => classifyUnsupportedClassVersion(scanText, primary));
  cands['crash.env.lock'] = check('env-lock', () => classifyEnvLock(scanText, primary));

  const dependency = check('dependency', () => classifyMissingDependency(`${failure || ''}\n${scanText || ''}`, primary, context));
  const modLoadAnswer = check('mod-load', () => Boolean(isModLoad(combined, failure, exception)));
  const modLoadSignal = modLoadAnswer === true;
  const modLoad = !modLoadSignal ? null : check('mod-load', () => {
    const scriptish = /kubejs|\bscripts?\b|\.js\b/i.test(combined);
    // The report's own failure message says which language provider is missing. One file only: two name none.
    if (failure && [...failure.matchAll(new RegExp(NEEDS_LANGUAGE_PROVIDER.source, 'gi'))].length === 1
      && WE_HAVE_FOUND.test(scanText || '')) {
      return languageProvider(`${failure}\n${scanText}`, context, primary);
    }
    const suspect = statedSuspect(crash, decidedId, modFile, knownIds) || primary;
    const linked = primary || suspect;
    const details = enrichModRuntimeDetails(scanText, linked, exception);
    return classification('mod', scriptish ? FK_MOD_LOAD_SCRIPT : FK_MOD_LOAD_FAILED,
      suspect, linked, null,
      severalFailed(crash) ? [say('text.crash.narrator.hint_mod_listed_one_by_one')] : hintsMod(suspect, combined, details, context, scanText, crash),
      details);
  });
  if (modLoad && modLoad.failure_kind === FK_MOD_LOAD_SCRIPT) cands['crash.mod.load-script'] = modLoad;
  if (modLoad && modLoad.failure_kind === FK_MOD_LOAD_FAILED) cands['crash.mod.load-error'] = modLoad;
  // The rule says a dependency is the cause. With no pair to read, the mod and the steps are the general ones.
  if (dependency) cands['crash.mod.load-dependency'] = dependency;
  else if (modLoad && modLoad.failure_kind !== FK_MOD_LOAD_SCRIPT) {
    cands['crash.mod.load-dependency'] = { ...modLoad, failure_kind: FK_MOD_LOAD_DEPENDENCY };
  }

  cands['crash.mod.runtime'] = check('mod-runtime', () => {
    const suspect = statedSuspect(crash, decidedId, modFile, knownIds) || primary;
    let linked = primary || suspect;
    const details = enrichModRuntimeDetails(scanText, linked, exception);
    let runtimeSuspect = suspect;
    let early = primary == null && decided ? null : calledTooEarly(exception, scanText, knownIds);
    // The frames are read in the order of the text, so the mod that was called early must be the one that threw.
    if (early && decidedId != null && early[0] !== decidedId) early = null;
    if (early) {
      runtimeSuspect = early[1];
      linked = early[1];
      details.thrower_mod = early[0];
      details.caller_mod = early[1];
    }
    let runtimeHints = hintsMod(runtimeSuspect, combined, details, context, scanText, crash);
    if (api && !early) {
      runtimeSuspect = api.mod;
      linked = api.mod;
      details[api.kind === 'lacks' ? 'api_lacks' : 'api_caller'] = api.mod;
      details[api.kind === 'lacks' ? 'api_expects' : 'api_called'] = api.other;
      runtimeHints = [
        say('text.crash.narrator.hint_api_mismatch_backup'),
        say('text.crash.narrator.hint_api_mismatch_update', { mod: api.mod, other: api.other }),
      ];
    }
    return classification('mod', FK_MOD_RUNTIME, runtimeSuspect, linked, null, runtimeHints, details);
  });
  cands['crash.loader.failed'] = classification('loader', FK_LOADER, null, primary, null, hintsLoader());
  for (const k of Object.keys(cands)) if (!cands[k]) delete cands[k];
  for (const k of Object.keys(cands)) {
    const c = cands[k];
    if (listedKind(crash, c.failure_kind)) cands[k] = unnamed(c);
    // A word of the part that was read may be suspected. What the whole report proves is not known.
    else if (crash?.owner_cut === true && decidedId == null) cands[k] = { ...c, primary_mod_id: null };
  }

  // Unknown has no rule: a crash nothing matches carries no rule hit. The fallback answer is kept here.
  cands['crash.other.unknown'] = classification('unknown', FK_UNKNOWN, null, primary, null, hintsUnknown());
  return {
    primary: primary || null,
    stall: stall || null,
    oom,
    scan: scanText || '',
    bootFailed: context.bootFailed,
    modLoad: modLoadSignal,
    modFrame: hasModFrame(scanText, primary, crash),
    modFileId: sanitizeModId(modFile, knownIds) || '',
    signals,
    candidates: cands,
    dropped,
  };
}
