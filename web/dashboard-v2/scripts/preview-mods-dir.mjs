/**
 * Build preview running_mods / facts mods from a real mods/ directory.
 * Set PREVIEW_MODS_DIR to enable (e.g. a Prism/MultiMC instance mods folder).
 */
import { existsSync, readdirSync, statSync } from 'node:fs';
import { basename, join } from 'node:path';
import { parseFabricModJson, parseModsToml } from './preview-mods-toml.mjs';
import { META_PATHS, openJarZip, readZipEntryTextFromBuffer } from './preview-mods-zip.mjs';

const VERSION_TOKEN = /^(?:v)?\d+(?:\.\d+)+(?:[.+_-][A-Za-z0-9.+_-]+)?$/i;
const LOADERISH = /^(neoforge|forge|fabric|quilt|mc\d|minecraft)$/i;
const JARJAR_RE = /^META-INF\/jarjar\/.+\.jar$/i;
const JAR_META_PATHS = META_PATHS;
const PNG_SIG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
export const PREVIEW_ICON_MAX_BYTES = 1_048_576;

/** @returns {{ w: number, h: number } | null} */
export function pngSize(buf) {
  if (!buf || buf.length < 24 || !buf.subarray(0, 8).equals(PNG_SIG)) return null;
  const w = buf.readUInt32BE(16);
  const h = buf.readUInt32BE(20);
  return w > 0 && h > 0 ? { w, h } : null;
}

export function normalizeLogoPath(logoFile) {
  if (!logoFile) return null;
  const p = String(logoFile).trim().replace(/\\/g, '/').replace(/^\/+/, '');
  if (!p || p.includes('..') || !/\.png$/i.test(p)) return null;
  return p;
}

function logoFromZip(zip, logoFile) {
  const path = normalizeLogoPath(logoFile);
  if (!path) return null;
  const size = pngSize(zip.read(path));
  return size ? { logo_path: path, logo_w: size.w, logo_h: size.h } : null;
}

/**
 * Heuristic parse of a jar filename into id / version / display name.
 * Good enough for preview inventory; Modrinth scan enriches via hash.
 */
export function parseJarFilename(fileName) {
  const disabled = /\.jar\.disabled$/i.test(fileName);
  const jar_file = fileName;
  const base = fileName.replace(/\.jar(?:\.disabled)?$/i, '');
  const parts = base.split(/[-_]/).filter(Boolean);
  if (!parts.length) {
    return { id: 'unknown', version: '?', display_name: base || fileName, jar_file, disabled };
  }

  let versionIdx = -1;
  for (let i = parts.length - 1; i >= 1; i -= 1) {
    if (VERSION_TOKEN.test(parts[i]) || /^\d+\.\d+/.test(parts[i])) {
      versionIdx = i;
      break;
    }
  }

  let idParts = versionIdx > 0 ? parts.slice(0, versionIdx) : parts.slice(0, 1);
  // Drop trailing loader tokens from id
  while (idParts.length > 1 && LOADERISH.test(idParts[idParts.length - 1])) {
    idParts = idParts.slice(0, -1);
  }
  // Drop leading "mc1.21" style
  while (idParts.length > 1 && LOADERISH.test(idParts[0])) {
    idParts = idParts.slice(1);
  }

  const id = idParts.join('_').toLowerCase().replace(/[^a-z0-9_]/g, '_') || 'unknown';
  const version =
    versionIdx >= 0
      ? parts.slice(versionIdx).filter((p) => !LOADERISH.test(p)).join('-') || parts[versionIdx]
      : '?';
  const display_name = idParts
    .map((p) => (p.length <= 3 ? p.toUpperCase() : p.charAt(0).toUpperCase() + p.slice(1)))
    .join(' ');

  return { id, version, display_name, jar_file, disabled };
}

/**
 * List META-INF/jarjar/*.jar entries inside a parent jar (preview only).
 * Reads the zip central directory. Windows `tar -tf` hangs on some jars and
 * stalls the whole mods-folder scan.
 */
export function listJarInJarEntries(jarPath) {
  if (!jarPath || !existsSync(jarPath)) return [];
  const zip = openJarZip(jarPath);
  if (!zip) return [];
  try {
    const out = [];
    const seen = new Set();
    for (const name of zip.names) {
      const nested_path = name.trim().replace(/^\.\//, '');
      if (!JARJAR_RE.test(nested_path)) continue;
      const file = basename(nested_path);
      const parsed = parseJarFilename(file);
      const id = parsed.id;
      if (!id || seen.has(id)) continue;
      seen.add(id);
      out.push({
        id,
        display_name: parsed.display_name,
        version: parsed.version !== '?' ? parsed.version : undefined,
        nested_path,
      });
    }
    return out;
  } finally {
    zip.close();
  }
}

function blocksFromMeta(extracted, filename) {
  if (!extracted) return [];
  if (extracted.name.endsWith('.toml')) {
    return parseModsToml(extracted.text).map((block) => ({
      id: block.modId,
      version: block.version || filename.version,
      display_name: block.displayName || filename.display_name,
      dependencies: block.dependencies,
      logo_file: block.logoFile,
    }));
  }
  const fabric = parseFabricModJson(extracted.text);
  if (!fabric) return [];
  return [
    {
      id: fabric.modId,
      version: fabric.version || filename.version,
      display_name: fabric.displayName || filename.display_name,
      dependencies: fabric.dependencies,
    },
  ];
}

function isOneLevelNestedJar(name) {
  const n = name.replace(/\\/g, '/');
  if (!n.startsWith('META-INF/') || !/\.jar$/i.test(n)) return false;
  return (n.match(/\//g) || []).length === 2;
}

/**
 * @param {string} jarPath
 * @param {{ id: string, version: string, display_name: string }} filename
 * @returns {{ blocks: { id: string, version: string, display_name: string, dependencies: object[] }[], nested: { id: string, display_name?: string, version?: string, nested_path: string }[] }}
 */
export function metadataFromJar(jarPath, filename) {
  const zip = openJarZip(jarPath);
  if (!zip) return { blocks: [], nested: [] };
  try {
    let extracted = null;
    for (const path of JAR_META_PATHS) {
      const buf = zip.read(path);
      if (!buf) continue;
      extracted = { name: path, text: buf.toString('utf8') };
      break;
    }
    const blocks = blocksFromMeta(extracted, filename);
    for (const b of blocks) {
      const logo = b.logo_file ? logoFromZip(zip, b.logo_file) : null;
      if (logo) Object.assign(b, logo);
      delete b.logo_file;
    }
    const nested = [];
    const seen = new Set();
    for (const name of zip.names) {
      if (!isOneLevelNestedJar(name)) continue;
      const inner = zip.read(name);
      if (!inner) continue;
      const meta = readZipEntryTextFromBuffer(inner, JAR_META_PATHS);
      if (!meta) continue;
      const innerBlocks = blocksFromMeta(meta, filename);
      for (const b of innerBlocks) {
        if (!b.id || seen.has(b.id)) continue;
        seen.add(b.id);
        nested.push({
          id: b.id,
          display_name: b.display_name,
          version: b.version,
          nested_path: name,
        });
      }
    }
    return { blocks, nested };
  } finally {
    zip.close();
  }
}

export function resolvePreviewModsDir(env = process.env) {
  const raw = String(env.PREVIEW_MODS_DIR || '').trim();
  return raw || null;
}

/**
 * @param {string} dir
 * @param {{ nested?: boolean }} [opts] `nested: false` skips jar-in-jar listing (faster overlay).
 * @returns {{ id: string, version: string, display_name: string, jar_file: string, jar?: string, disabled?: boolean, jar_path: string, dependencies?: object[], jar_in_jar?: object[], nested_mod_ids?: string[] }[]}
 */
export function loadPreviewModsFromDir(dir, { nested = true } = {}) {
  if (!dir || !existsSync(dir)) return [];
  const entries = readdirSync(dir);
  const mods = [];
  const seen = new Map();

  for (const name of entries) {
    if (!/\.jar(?:\.disabled)?$/i.test(name)) continue;
    const jar_path = join(dir, name);
    let st;
    try {
      st = statSync(jar_path);
    } catch {
      continue;
    }
    if (!st.isFile()) continue;

    const parsed = parseJarFilename(name);
    const { blocks: fromJar, nested: jarNested } = metadataFromJar(jar_path, parsed);
    const blocks = fromJar.length
      ? fromJar
      : [{ id: parsed.id, version: parsed.version, display_name: parsed.display_name, dependencies: [] }];

    const jar_in_jar = jarNested.length
      ? jarNested
      : nested
        ? listJarInJarEntries(jar_path)
        : [];

    for (const block of blocks) {
      let id = block.id;
      if (seen.has(id)) {
        const n = seen.get(id) + 1;
        seen.set(id, n);
        id = `${id}_${n}`;
      } else {
        seen.set(id, 1);
      }

      const row = {
        id,
        version: block.version || parsed.version,
        display_name: block.display_name || parsed.display_name,
        jar_file: parsed.jar_file,
        jar: parsed.jar_file,
        disabled: parsed.disabled || undefined,
        jar_path,
      };
      if (block.dependencies?.length) row.dependencies = block.dependencies;
      if (block.logo_path) {
        row.logo_path = block.logo_path;
        row.logo_w = block.logo_w;
        row.logo_h = block.logo_h;
      }
      if (jar_in_jar.length) {
        row.jar_in_jar = jar_in_jar;
        row.nested_mod_ids = jar_in_jar.map((j) => j.id);
      }
      mods.push(row);
    }
  }

  mods.sort((a, b) => a.display_name.localeCompare(b.display_name));
  return mods;
}

/** Strip absolute paths before writing into committed/session fixtures. */
export function toFixtureRunningMods(mods) {
  return mods.map(({ jar_path: _p, ...rest }) => rest);
}

/**
 * Preview twin of GET /api/mods/icon: PNG bytes of a mod's jar logo, or null.
 * @param {string} dir mods folder
 * @param {Record<string, unknown>[]} mods rows from loadPreviewModsFromDir / toFixtureRunningMods
 * @param {string} id
 */
export function readPreviewModIcon(dir, mods, id) {
  const mod = mods.find((m) => m.id === id);
  if (!dir || !mod?.logo_path || !mod.jar_file) return null;
  const zip = openJarZip(join(dir, basename(String(mod.jar_file))));
  if (!zip) return null;
  try {
    const buf = zip.read(String(mod.logo_path));
    if (!buf || buf.length > PREVIEW_ICON_MAX_BYTES || !pngSize(buf)) return null;
    return buf;
  } finally {
    zip.close();
  }
}

export function previewModsDirLabel(dir) {
  return dir ? basename(dir) : '';
}
