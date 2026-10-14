/**
 * Preview-only parse of NeoForge/Forge mods.toml and fabric.mod.json.
 * Mirrors watchtower-core ModJarMetadataReader enough for Tree edges (modId + mandatory).
 */

function unquote(value) {
  const v = String(value ?? '').trim();
  if (v.startsWith('"""')) {
    const end = v.indexOf('"""', 3);
    return (end > 0 ? v.slice(3, end) : v.slice(3)).trim();
  }
  if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) {
    return v.slice(1, -1);
  }
  return v;
}

/** Drop `#` comments that are not inside quotes. */
function stripTomlComment(line) {
  let inQuote = false;
  let quote = '';
  for (let i = 0; i < line.length; i += 1) {
    const c = line[i];
    if (!inQuote && c === '#') return line.slice(0, i).trimEnd();
    if (c === '"' || c === "'") {
      if (!inQuote) {
        inQuote = true;
        quote = c;
      } else if (c === quote) {
        inQuote = false;
      }
    }
  }
  return line;
}

function parseDepOwner(line) {
  const match = line.match(/^\[\[dependencies\.(.+)\]\]\s*$/);
  if (!match) return null;
  return unquote(match[1].trim());
}

function isTemplate(value) {
  return typeof value === 'string' && value.includes('${');
}

function parseDependency(fields) {
  const modId = fields.modId;
  if (!modId) return null;
  const type = (fields.type || 'required').toLowerCase();
  if (type === 'incompatible' || type === 'disallowed') return null;
  let mandatory = type !== 'optional';
  if (Object.prototype.hasOwnProperty.call(fields, 'mandatory')) {
    mandatory = String(fields.mandatory).toLowerCase() === 'true';
  }
  if (type === 'optional') mandatory = false;
  const versionRange = fields.versionRange && !isTemplate(fields.versionRange) ? fields.versionRange : undefined;
  return {
    modId,
    type: fields.type || 'required',
    mandatory,
    side: fields.side || undefined,
    versionRange,
  };
}

function flushDep(owner, fields, depsByMod) {
  if (!owner) return;
  const dep = parseDependency(fields);
  if (!dep) return;
  const list = depsByMod.get(owner) ?? [];
  list.push(dep);
  depsByMod.set(owner, list);
}

function flushMod(mods, current) {
  const modId = current.modId;
  if (!modId) return;
  mods.push({
    modId,
    version: current.version,
    displayName: current.displayName,
    description: current.description,
    modLoader: current.modLoader,
    modType: current.modType,
    logoFile: current.logoFile,
  });
}

/**
 * @param {string} toml
 * @returns {{ modId: string, version?: string, displayName?: string, logoFile?: string, dependencies: { modId: string, mandatory: boolean, type?: string, side?: string, versionRange?: string }[] }[]}
 */
export function parseModsToml(toml) {
  if (!toml || !String(toml).trim()) return [];

  const mods = [];
  const depsByMod = new Map();
  let modFields = {};
  let depFields = {};
  let depOwner = null;
  let inMod = false;
  let sawSection = false;
  const topFields = {};

  for (const rawLine of String(toml).split(/\r?\n/)) {
    const line = stripTomlComment(rawLine.trim());
    if (!line || line.startsWith('#')) continue;
    if (line.startsWith('[')) sawSection = true;

    if (line.startsWith('[[mods]]')) {
      flushDep(depOwner, depFields, depsByMod);
      depOwner = null;
      depFields = {};
      flushMod(mods, modFields);
      modFields = {};
      inMod = true;
      continue;
    }

    if (line.startsWith('[[dependencies.')) {
      inMod = false;
      flushMod(mods, modFields);
      modFields = {};
      flushDep(depOwner, depFields, depsByMod);
      depFields = {};
      depOwner = parseDepOwner(line);
      continue;
    }

    if (line.startsWith('[[dependencies]]')) {
      inMod = false;
      flushMod(mods, modFields);
      modFields = {};
      flushDep(depOwner, depFields, depsByMod);
      depFields = {};
      depOwner = null;
      continue;
    }

    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    const value = unquote(line.slice(eq + 1));
    if (depOwner != null) {
      depFields[key] = value;
    } else if (inMod) {
      modFields[key] = value;
    } else if (!sawSection) {
      topFields[key] = value;
    }
  }
  flushDep(depOwner, depFields, depsByMod);
  flushMod(mods, modFields);

  return mods.map((block) => ({
    modId: block.modId,
    version: isTemplate(block.version) ? undefined : block.version,
    displayName: block.displayName,
    logoFile: block.logoFile || topFields.logoFile || undefined,
    dependencies: depsByMod.get(block.modId) ?? [],
  }));
}

/**
 * @param {string} text
 * @returns {{ modId: string, version?: string, displayName?: string, dependencies: { modId: string, mandatory: boolean, type: string }[] } | null}
 */
export function parseFabricModJson(text) {
  try {
    const j = JSON.parse(text);
    const modId = String(j.id || '').trim();
    if (!modId) return null;
    const dependencies = [];
    const depends = j.depends && typeof j.depends === 'object' ? j.depends : {};
    const recommends = j.recommends && typeof j.recommends === 'object' ? j.recommends : {};
    for (const modIdKey of Object.keys(depends)) {
      if (!modIdKey) continue;
      dependencies.push({ modId: modIdKey, mandatory: true, type: 'required' });
    }
    for (const modIdKey of Object.keys(recommends)) {
      if (!modIdKey) continue;
      dependencies.push({ modId: modIdKey, mandatory: false, type: 'optional' });
    }
    return {
      modId,
      version: typeof j.version === 'string' && !isTemplate(j.version) ? j.version : undefined,
      displayName: typeof j.name === 'string' ? j.name : undefined,
      dependencies,
    };
  } catch {
    return null;
  }
}
