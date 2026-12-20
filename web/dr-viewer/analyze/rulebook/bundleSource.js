/**
 * Where the DR viewer gets its rulebook: the copy shipped in web/dr-viewer/rulebook/, or a newer official
 * copy that came inside a dropped support pack. Nothing is fetched from the network. The shipped copy is a
 * relative file next to the page (read from disk under Node, with a relative fetch in the browser).
 */
import { gunzipSync } from '../../vendor/fflate/fflate.esm.js';
import { compare } from './versionCompare.js';

/** Where a support pack keeps the server's saved official copy. */
export const PACK_COPY_PATH = 'rulebook/current/rulebook.json.gz';

/** Reads a gzipped bundle. Throws a plain message when the bytes are not a rulebook bundle. */
export function parseBundleBytes(bytes, gunzip = gunzipSync) {
  let json;
  try {
    json = JSON.parse(new TextDecoder().decode(gunzip(bytes)));
  } catch {
    throw new Error('The rulebook file is not a readable bundle.');
  }
  if (!json || typeof json !== 'object' || Array.isArray(json)
      || typeof json.version !== 'string' || json.version === '' || !Array.isArray(json.rules)) {
    throw new Error('The rulebook file is not a rulebook bundle.');
  }
  const problem = formatProblem(json.format);
  if (problem) throw new Error(problem);
  return json;
}

/** The bundle format this viewer reads. Same rule as the Java loader (ruling D9). */
export const BUNDLE_FORMAT = 1;
const NEWER_WATCHTOWER = 'This rulebook needs a newer WatchTower.';

const BAD_FORMAT = "'format' in the bundle must be a whole number, 1 or more.";

/**
 * What is wrong with the format, or null. A missing or null format reads as 1. A whole number above BUNDLE_FORMAT is a
 * newer bundle. Anything else that is not a whole number from 1 up is a bad value.
 */
function formatProblem(format) {
  if (format === undefined || format === null) return null;
  if (typeof format !== 'number' || !Number.isInteger(format) || format < 1) return BAD_FORMAT;
  return format > BUNDLE_FORMAT ? NEWER_WATCHTOWER : null;
}

/** Reads the pack's official copy. Returns { bytes, version }; throws when it cannot be read. */
export function readPackCopy(bytes, gunzip = gunzipSync) {
  const bundle = parseBundleBytes(bytes, gunzip);
  return { bytes, version: bundle.version };
}

let builtinPromise = null;

/** The rulebook shipped with the viewer. Loaded once. */
export function loadBuiltinBundle() {
  if (!builtinPromise) {
    builtinPromise = (async () => {
      const url = new URL('../../rulebook/builtin.json.gz', import.meta.url);
      let bytes;
      if (typeof window === 'undefined' && typeof process !== 'undefined' && process.versions?.node) {
        const { readFile } = await import('node:fs/promises');
        const { fileURLToPath } = await import('node:url');
        bytes = new Uint8Array(await readFile(fileURLToPath(url)));
      } else {
        const res = await fetch(url);
        if (!res.ok) throw new Error(`The built-in rulebook could not be loaded (${res.status}).`);
        bytes = new Uint8Array(await res.arrayBuffer());
      }
      return parseBundleBytes(bytes);
    })();
    builtinPromise.catch(() => { builtinPromise = null; });
  }
  return builtinPromise;
}

/**
 * Picks the book to run: the pack's official copy when its version is higher than the shipped one,
 * otherwise the shipped one.
 * @returns {{ bundle: object, source: 'builtin'|'official (from pack)', signature: 'not checked'|null, notes: string[] }}
 */
export function chooseRulebook(builtin, packCopy) {
  const notes = [];
  if (packCopy && typeof packCopy.version === 'string' && compare(packCopy.version, builtin.version) === 'greater') {
    try {
      return {
        bundle: parseBundleBytes(packCopy.bytes),
        source: 'official (from pack)',
        signature: 'not checked',
        notes,
      };
    } catch (e) {
      notes.push(`The rulebook copy in this pack could not be used (${e.message}) The built-in rulebook was used.`);
    }
  }
  return { bundle: builtin, source: 'builtin', signature: null, notes };
}
