import { ApiError } from '../../api/client';
import { errorText } from '../../kit/format';
import { commentBody, parseNotes, type RangeInfo, type SettingNotes } from './tomlComments';

/**
 * Client-side TOML form helpers for Mods -> Configs.
 * Server (TomlFormModel) is source of truth for written bytes; this mirrors
 * applyValues for Form -> Raw preview and a line-based parse for fallback.
 *
 * Rules: a save rewrites only the lines the admin edited. Every other byte,
 * including comments, inline comments, key order, and line endings, stays intact.
 * Shapes this parser cannot round-trip are refused, matching the server.
 */

export type TomlFormField = {
  kind: 'bool' | 'integer' | 'number' | 'string' | 'array' | 'table';
  key: string;
  path: string;
  section: string;
  value?: unknown;
  /** Text the admin typed for a number, so `1.0` and `1e3` are written back as typed. */
  raw?: string;
  hint?: string;
  /** What the file says about this setting (or section, for a table). */
  comment?: string;
  default?: string;
  range?: RangeInfo;
  allowed?: string[];
  children?: TomlFormField[];
};

export type TomlFormParseResult = {
  formOk: boolean;
  fields: TomlFormField[];
  warnings: string[];
};

export type TomlRefusal =
  | 'array_of_tables'
  | 'multiline_string'
  | 'inline_table'
  | 'big_integer'
  | 'duplicate_key'
  | 'dotted_header'
  | 'multiline_array';

export const FORM_REFUSAL_SENTENCE = 'This file uses TOML the form cannot edit safely. Use Raw.';
export const UNDO_CONFIRM_SENTENCE = 'Undo all changes to this file since you opened it?';

class RefusalError extends Error {
  reason: TomlRefusal;
  constructor(reason: TomlRefusal) {
    super(`unsupported_structure: ${reason}`);
    this.reason = reason;
  }
}

const HEADER_OK = /^[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*$/;
const BARE_KEY = /^[A-Za-z0-9_-]+$/;
const ASSIGN = /^(\s*)([A-Za-z0-9_-]+)(\s*=\s*)(.*)$/;
const TABLE_LINE = /^\s*\[([^\]]+)\]\s*(?:#.*)?$/;
const DEC_INT = '(?:0|[1-9](?:_?\\d)*)';
const INT_TEXT = new RegExp(`^[+-]?${DEC_INT}$`);
const RADIX_TEXT = /^(?:0x[0-9A-Fa-f](?:_?[0-9A-Fa-f])*|0o[0-7](?:_?[0-7])*|0b[01](?:_?[01])*)$/;
const FLOAT_TEXT = new RegExp(
  `^[+-]?${DEC_INT}(?:\\.\\d(?:_?\\d)*(?:[eE][+-]?\\d(?:_?\\d)*)?|[eE][+-]?\\d(?:_?\\d)*)$`,
);
const SPECIAL_TEXT = /^[+-]?(?:inf|nan)$/;
const MAX_SAFE = BigInt(Number.MAX_SAFE_INTEGER);
const LINE_BREAK = /\r?\n/g;

function isTokenChar(c: string): boolean {
  return /[A-Za-z0-9_+\-.:]/.test(c);
}

function bigFromText(text: string): bigint | null {
  if (!INT_TEXT.test(text) && !RADIX_TEXT.test(text)) return null;
  return BigInt(text.replace(/_/g, ''));
}

function intFromText(text: string): number {
  const n = bigFromText(text);
  if (n === null) throw new Error(`unsupported value: ${text}`);
  if (n > MAX_SAFE || n < -MAX_SAFE) throw new RefusalError('big_integer');
  return Number(n);
}

function specialValue(text: string): string {
  if (text.endsWith('nan')) return 'nan';
  return text.startsWith('-') ? '-inf' : 'inf';
}

/** True when the typed text is a valid TOML number for the field kind. */
export function numberTextValid(kind: string, text: string): boolean {
  const t = text.trim();
  const safeInt = (): boolean => {
    const n = bigFromText(t);
    return n !== null && n <= MAX_SAFE && n >= -MAX_SAFE;
  };
  if (kind === 'integer') return safeInt();
  if (INT_TEXT.test(t)) return safeInt();
  if (SPECIAL_TEXT.test(t)) return true;
  return FLOAT_TEXT.test(t) && Number.isFinite(Number(t.replace(/_/g, '')));
}

/** Value a valid typed number stands for: a number, or opaque text for inf and nan. */
export function numberFromText(_kind: string, text: string): number | string {
  const t = text.trim();
  if (SPECIAL_TEXT.test(t)) return specialValue(t);
  const n = bigFromText(t);
  return n !== null ? Number(n) : Number(t.replace(/_/g, ''));
}

type ParsedValue = { kind: TomlFormField['kind']; value: unknown; end: number };

function parseBasicString(s: string, open: number): { value: string; end: number } {
  let out = '';
  let i = open + 1;
  while (i < s.length) {
    const c = s[i]!;
    if (c === '"') return { value: out, end: i + 1 };
    if (c !== '\\') {
      out += c;
      i++;
      continue;
    }
    const e = s[i + 1];
    i += 2;
    switch (e) {
      case 'b': out += '\b'; break;
      case 't': out += '\t'; break;
      case 'n': out += '\n'; break;
      case 'f': out += '\f'; break;
      case 'r': out += '\r'; break;
      case '"': out += '"'; break;
      case '\\': out += '\\'; break;
      case 'u':
      case 'U': {
        const len = e === 'u' ? 4 : 8;
        const hex = s.slice(i, i + len);
        if (hex.length !== len || !/^[0-9A-Fa-f]+$/.test(hex)) throw new Error('bad escape');
        const cp = parseInt(hex, 16);
        if (cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff)) throw new Error('bad escape');
        out += String.fromCodePoint(cp);
        i += len;
        break;
      }
      default:
        throw new Error('bad escape');
    }
  }
  throw new Error('bad string');
}

function skipSpace(s: string, i: number): number {
  while (i < s.length && (s[i] === ' ' || s[i] === '\t')) i++;
  return i;
}

function parseValueAt(s: string, start: number, inArray = false): ParsedValue {
  const i = start;
  const c = s[i];
  if (c === undefined) throw new Error('missing value');
  if (c === '"') {
    if (s.startsWith('"""', i)) throw new RefusalError('multiline_string');
    const r = parseBasicString(s, i);
    return { kind: 'string', value: r.value, end: r.end };
  }
  if (c === "'") {
    if (s.startsWith("'''", i)) throw new RefusalError('multiline_string');
    const close = s.indexOf("'", i + 1);
    if (close < 0) throw new Error('bad string');
    return { kind: 'string', value: s.slice(i + 1, close), end: close + 1 };
  }
  if (c === '{') throw new RefusalError('inline_table');
  if (c === '[') {
    const items: unknown[] = [];
    let j = skipSpace(s, i + 1);
    for (;;) {
      if (j >= s.length || s[j] === '#') throw new RefusalError('multiline_array');
      if (s[j] === ']') return { kind: 'array', value: items, end: j + 1 };
      const item = parseValueAt(s, j, true);
      items.push(item.value);
      j = skipSpace(s, item.end);
      if (j >= s.length || s[j] === '#') throw new RefusalError('multiline_array');
      if (s[j] === ',') j = skipSpace(s, j + 1);
      else if (s[j] !== ']') throw new Error('bad array');
    }
  }
  let j = i;
  while (j < s.length && isTokenChar(s[j]!)) j++;
  const token = s.slice(i, j);
  if (!token) throw new Error(`unsupported value: ${s.slice(i)}`);
  if (token === 'true' || token === 'false') return { kind: 'bool', value: token === 'true', end: j };
  if (INT_TEXT.test(token) || RADIX_TEXT.test(token)) return { kind: 'integer', value: intFromText(token), end: j };
  if (FLOAT_TEXT.test(token)) return { kind: 'number', value: Number(token.replace(/_/g, '')), end: j };
  if (SPECIAL_TEXT.test(token)) {
    if (inArray) throw new Error('unsupported_structure: array element');
    return { kind: 'number', value: specialValue(token), end: j };
  }
  throw new Error(`unsupported value: ${token}`);
}

function parseRhs(rhs: string): ParsedValue {
  const v = parseValueAt(rhs, 0);
  const rest = skipSpace(rhs, v.end);
  if (rest < rhs.length && rhs[rest] !== '#') throw new Error('unexpected text after value');
  return v;
}

/** Patch leaf values into existing TOML text while preserving comments and layout. */
export function applyTomlValues(originalToml: string, fields: TomlFormField[]): string {
  if (!Array.isArray(fields)) throw new Error('fields required');
  const values = new Map<string, unknown>();
  const kinds = new Map<string, TomlFormField['kind']>();
  const raws = new Map<string, string>();
  collectLeafValues(fields, values, kinds, raws);
  if (!originalToml) return serializeTomlFields(fields);

  const parsed = parseTomlForm(originalToml);
  if (!parsed.formOk) throw new Error(parsed.warnings[0] ?? 'file cannot be edited with the form');
  const originals = new Map<string, unknown>();
  collectLeafValues(parsed.fields, originals, new Map(), new Map());

  let out = '';
  let currentTable = '';
  let pos = 0;
  LINE_BREAK.lastIndex = 0;
  for (;;) {
    const m = LINE_BREAK.exec(originalToml);
    const lineEnd = m ? m.index : originalToml.length;
    const raw = originalToml.slice(pos, lineEnd);
    const tableMatch = raw.match(TABLE_LINE);
    if (tableMatch) {
      currentTable = tableMatch[1]!.trim();
      out += raw;
    } else {
      out += patchLine(raw, currentTable, values, kinds, raws, originals);
    }
    if (!m) break;
    out += m[0];
    pos = m.index + m[0].length;
  }
  return out;
}

function patchLine(
  raw: string,
  currentTable: string,
  values: Map<string, unknown>,
  kinds: Map<string, TomlFormField['kind']>,
  raws: Map<string, string>,
  originals: Map<string, unknown>,
): string {
  const trimmed = raw.trim();
  if (!trimmed || trimmed.startsWith('#') || trimmed.startsWith('[')) return raw;
  const assign = raw.match(ASSIGN);
  if (!assign) return raw;
  const key = assign[2]!;
  const path = currentTable ? `${currentTable}.${key}` : key;
  if (!values.has(path)) return raw;
  const next = values.get(path);
  const rhs = assign[4]!;
  const valueEnd = parseRhs(rhs).end;
  const typed = raws.get(path);
  const unchanged =
    originals.has(path) &&
    jsonValuesEqual(originals.get(path), next) &&
    (typed === undefined || typed.trim() === rhs.slice(0, valueEnd));
  if (unchanged) return raw;
  return `${assign[1]}${key}${assign[3]}${formatLeaf(kinds.get(path)!, next, typed)}${rhs.slice(valueEnd)}`;
}

function collectLeafValues(
  fields: TomlFormField[],
  out: Map<string, unknown>,
  kinds: Map<string, TomlFormField['kind']>,
  raws: Map<string, string>,
): void {
  for (const o of fields) {
    if (!o || typeof o !== 'object') throw new Error('invalid field');
    if (o.kind === 'table') {
      collectLeafValues(o.children ?? [], out, kinds, raws);
      continue;
    }
    if (!['bool', 'integer', 'number', 'string', 'array'].includes(o.kind)) {
      throw new Error(`invalid field kind: ${o.kind}`);
    }
    out.set(o.path, o.value);
    kinds.set(o.path, o.kind);
    if (typeof o.raw === 'string') raws.set(o.path, o.raw);
  }
}

function jsonValuesEqual(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (Array.isArray(a) && Array.isArray(b)) {
    if (a.length !== b.length) return false;
    return a.every((v, i) => jsonValuesEqual(v, b[i]));
  }
  return false;
}

function formatLeaf(kind: TomlFormField['kind'], value: unknown, raw?: string): string {
  if (kind !== 'integer' && kind !== 'number') return formatValue(value);
  if (raw !== undefined) {
    const t = raw.trim();
    if (!numberTextValid(kind, t)) throw new Error('invalid number');
    return kind === 'number' && INT_TEXT.test(t) ? `${t}.0` : t;
  }
  if (typeof value !== 'number' || !Number.isFinite(value)) throw new Error('invalid number');
  if (kind === 'integer') {
    if (!Number.isSafeInteger(value)) throw new Error('invalid number');
    return String(value);
  }
  return Number.isInteger(value) && !/[eE]/.test(String(value)) ? `${value}.0` : String(value);
}

/** Serialize TOML form fields from scratch when no original TOML text is present. */
export function serializeTomlFields(fields: TomlFormField[]): string {
  if (!Array.isArray(fields)) {
    throw new Error('fields required');
  }
  const lines: string[] = [];
  const rootScalars: TomlFormField[] = [];
  const tables: TomlFormField[] = [];
  for (const o of fields) {
    if (!o || typeof o !== 'object') throw new Error('invalid field');
    if (o.kind === 'table') tables.push(o);
    else rootScalars.push(o);
  }
  for (const leaf of rootScalars) {
    lines.push(writeLeafLine(leaf));
  }
  if (rootScalars.length && tables.length) {
    lines.push('');
  }
  tables.forEach((t, i) => {
    if (i > 0) lines.push('');
    writeTableLines(lines, t, t.path);
  });
  if (!lines.length) return '';
  return lines.join('\n') + '\n';
}

/** Parse TOML text into form fields, or return `formOk: false` on unsupported constructs. */
export function parseTomlForm(tomlText: string): TomlFormParseResult {
  const warnings: string[] = [];
  if (tomlText == null) {
    return { formOk: false, fields: [], warnings: ['empty'] };
  }

  type Pending = { key: string; path: string; section: string; value: unknown; kind: TomlFormField['kind']; notes: SettingNotes };
  const pending: Pending[] = [];
  const sectionNotes = new Map<string, string>();
  const headers = new Set<string>();
  const paths = new Set<string>();
  let sectionPath = '';
  let noteBuf: string[] = [];
  const lines = tomlText.split(/\r?\n/);

  try {
    for (const raw of lines) {
      const line = raw.trim();
      if (!line) {
        noteBuf = [];
        continue;
      }
      if (line.startsWith('#')) {
        noteBuf.push(commentBody(line));
        continue;
      }
      if (line.startsWith('[[')) throw new RefusalError('array_of_tables');
      if (line.startsWith('[')) {
        const tableMatch = line.match(/^\[([^\]]*)\]\s*(?:#.*)?$/);
        if (!tableMatch) throw new Error(`unrecognized line: ${line}`);
        const inner = tableMatch[1]!.trim();
        if (!HEADER_OK.test(inner)) throw new RefusalError('dotted_header');
        if (headers.has(inner)) throw new RefusalError('duplicate_key');
        headers.add(inner);
        sectionPath = inner;
        const sectionComment = parseNotes(noteBuf).comment;
        if (sectionComment) sectionNotes.set(inner, sectionComment);
        noteBuf = [];
        continue;
      }
      const eq = line.indexOf('=');
      if (eq < 0) throw new Error(`unrecognized line: ${line}`);
      const key = line.slice(0, eq).trim();
      if (!BARE_KEY.test(key)) {
        if (/[.'"]/.test(key)) throw new RefusalError('dotted_header');
        throw new Error(`bad key: ${key}`);
      }
      const assign = raw.match(ASSIGN);
      if (!assign) throw new Error(`unrecognized line: ${line}`);
      const parsed = parseRhs(assign[4]!);
      const dotted = sectionPath ? `${sectionPath}.${key}` : key;
      if (paths.has(dotted)) throw new RefusalError('duplicate_key');
      paths.add(dotted);
      const section = sectionPath.includes('.')
        ? sectionPath.slice(sectionPath.lastIndexOf('.') + 1)
        : sectionPath;
      const notes = parseNotes(noteBuf);
      noteBuf = [];
      pending.push({ key, path: dotted, section, kind: parsed.kind, value: parsed.value, notes });
    }
    return { formOk: true, fields: nestPending(pending, sectionNotes), warnings };
  } catch (e) {
    return {
      formOk: false,
      fields: [],
      warnings: [e instanceof Error ? e.message : 'parse error'],
    };
  }
}

function nestPending(
  pending: {
    key: string;
    path: string;
    section: string;
    value: unknown;
    kind: TomlFormField['kind'];
    notes: SettingNotes;
  }[],
  sectionNotes: Map<string, string>,
): TomlFormField[] {
  const root: TomlFormField[] = [];
  const tables = new Map<string, TomlFormField>();

  function ensureTable(dotted: string): TomlFormField {
    const existing = tables.get(dotted);
    if (existing) return existing;
    const parts = dotted.split('.');
    const key = parts[parts.length - 1]!;
    const parentPath = parts.slice(0, -1).join('.');
    const node: TomlFormField = {
      kind: 'table',
      key,
      path: dotted,
      section: parentPath.includes('.')
        ? parentPath.slice(parentPath.lastIndexOf('.') + 1)
        : parentPath,
      ...(sectionNotes.has(dotted) ? { comment: sectionNotes.get(dotted) } : {}),
      children: [],
    };
    tables.set(dotted, node);
    if (!parentPath) {
      root.push(node);
    } else {
      ensureTable(parentPath).children!.push(node);
    }
    return node;
  }

  for (const p of pending) {
    const leaf: TomlFormField = {
      kind: p.kind,
      key: p.key,
      path: p.path,
      section: p.section,
      value: p.value,
      ...(p.notes.hint ? { hint: p.notes.hint } : {}),
      ...(p.notes.comment ? { comment: p.notes.comment } : {}),
      ...(p.notes.default ? { default: p.notes.default } : {}),
      ...(p.notes.range ? { range: p.notes.range } : {}),
      ...(p.notes.allowed ? { allowed: p.notes.allowed } : {}),
    };
    const parentPath = p.path.includes('.') ? p.path.slice(0, p.path.lastIndexOf('.')) : '';
    if (!parentPath) {
      root.push(leaf);
    } else {
      ensureTable(parentPath).children!.push(leaf);
    }
  }
  return root;
}

function writeLeafLine(leaf: TomlFormField): string {
  const kind = leaf.kind;
  if (!['bool', 'integer', 'number', 'string', 'array'].includes(kind)) {
    throw new Error(`invalid field kind: ${kind}`);
  }
  return `${leaf.key} = ${formatLeaf(kind, leaf.value, leaf.raw)}`;
}

function writeTableLines(lines: string[], table: TomlFormField, dottedPath: string): void {
  lines.push(`[${dottedPath}]`);
  const children = table.children ?? [];
  const nested: TomlFormField[] = [];
  for (const child of children) {
    if (child.kind === 'table') nested.push(child);
    else lines.push(writeLeafLine(child));
  }
  for (const n of nested) {
    lines.push('');
    writeTableLines(lines, n, n.path);
  }
}

function escapeToml(s: string): string {
  let out = '';
  for (const c of s) {
    switch (c) {
      case '\\': out += '\\\\'; break;
      case '"': out += '\\"'; break;
      case '\n': out += '\\n'; break;
      case '\r': out += '\\r'; break;
      case '\t': out += '\\t'; break;
      case '\b': out += '\\b'; break;
      case '\f': out += '\\f'; break;
      default: {
        const code = c.codePointAt(0)!;
        out += code < 0x20 || code === 0x7f ? `\\u${code.toString(16).toUpperCase().padStart(4, '0')}` : c;
      }
    }
  }
  return out;
}

function formatValue(value: unknown): string {
  if (value === null || value === undefined) return '""';
  if (typeof value === 'boolean') return value ? 'true' : 'false';
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) throw new Error('cannot serialize value');
    return String(value);
  }
  if (typeof value === 'string') {
    return `"${escapeToml(value)}"`;
  }
  if (Array.isArray(value)) {
    return `[${value.map((v) => formatValue(v)).join(', ')}]`;
  }
  throw new Error('cannot serialize value');
}

/** Deep-clone field tree and set a leaf value by path. */
export function setFieldValueByPath(
  fields: TomlFormField[],
  path: string,
  value: unknown,
  raw?: string,
): TomlFormField[] {
  return fields.map((f) => {
    if (f.kind === 'table') {
      return { ...f, children: setFieldValueByPath(f.children ?? [], path, value, raw) };
    }
    if (f.path === path) {
      const { raw: _old, ...rest } = f;
      return raw === undefined ? { ...rest, value } : { ...rest, value, raw };
    }
    return f;
  });
}

/** Flatten leaf fields for form rendering. */
export function flattenLeaves(fields: TomlFormField[]): TomlFormField[] {
  const out: TomlFormField[] = [];
  const walk = (nodes: TomlFormField[]) => {
    for (const n of nodes) {
      if (n.kind === 'table') walk(n.children ?? []);
      else out.push(n);
    }
  };
  walk(fields);
  return out;
}

export function fieldsEqual(a: TomlFormField[], b: TomlFormField[]): boolean {
  return JSON.stringify(a) === JSON.stringify(b);
}

/** Raw -> Form transition: returns parsed fields or null when raw text cannot safely parse. */
export function tryEnterForm(draft: string): { fields: TomlFormField[] } | null {
  const parsed = parseTomlForm(draft);
  if (!parsed.formOk || parsed.fields.length === 0) return null;
  return { fields: parsed.fields };
}

/** Form -> Raw transition: patches current form edits onto `base`, dropping invalid number inputs. */
export function fieldsToRaw(base: string, fields: TomlFormField[]): string {
  const bad = new Set(
    flattenLeaves(fields)
      .filter((f) => (f.kind === 'integer' || f.kind === 'number') && f.raw !== undefined && !numberTextValid(f.kind, f.raw))
      .map((f) => f.path),
  );
  if (bad.size === 0) return applyTomlValues(base, fields);
  const original = new Map(flattenLeaves(parseTomlForm(base).fields).map((f) => [f.path, f]));
  const strip = (nodes: TomlFormField[]): TomlFormField[] =>
    nodes.map((n) => {
      if (n.kind === 'table') return { ...n, children: strip(n.children ?? []) };
      if (!bad.has(n.path)) return n;
      const { raw: _raw, ...rest } = original.get(n.path) ?? n;
      return rest;
    });
  return applyTomlValues(base, strip(fields));
}

/** Normalize raw API fields payload into typed TomlFormField nodes. */
export function coerceFields(raw: unknown): TomlFormField[] {
  if (!Array.isArray(raw)) return [];
  const out: TomlFormField[] = [];
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue;
    const row = item as Record<string, unknown>;
    const kind = String(row.kind ?? '') as TomlFormField['kind'];
    if (!['bool', 'integer', 'number', 'string', 'array', 'table'].includes(kind)) continue;
    out.push({
      kind,
      key: String(row.key ?? ''),
      path: String(row.path ?? ''),
      section: String(row.section ?? ''),
      ...(row.value !== undefined ? { value: row.value } : {}),
      ...(typeof row.raw === 'string' ? { raw: row.raw } : {}),
      ...(row.hint != null && String(row.hint).trim() ? { hint: String(row.hint) } : {}),
      ...(typeof row.comment === 'string' && row.comment.trim() ? { comment: row.comment } : {}),
      ...(typeof row.default === 'string' && row.default.trim() ? { default: row.default } : {}),
      ...(row.range && typeof row.range === 'object' ? { range: row.range as RangeInfo } : {}),
      ...(Array.isArray(row.allowed) ? { allowed: row.allowed.map(String) } : {}),
      ...(Array.isArray(row.children) ? { children: coerceFields(row.children) } : {}),
    });
  }
  return out;
}

/** Undo asks first: the first click asks, only the second runs. */
export function undoFlow(asking: boolean): 'ask' | 'run' {
  return asking ? 'run' : 'ask';
}

/** True when the form refuses this text. Empty or comment-only files are not refusals. */
export function isFormRefused(draft: string): boolean {
  return !!draft.trim() && !parseTomlForm(draft).formOk;
}

/** Two-step undo click handler. */
export function undoClick(asking: boolean, handlers: { ask: () => void; run: () => void }): void {
  if (undoFlow(asking) === 'run') handlers.run();
  else handlers.ask();
}

function normPath(s: string): string {
  return s.trim().toLowerCase().replace(/\\/g, '/');
}

const CONFIG_EXT = /\.(toml|json|json5|cfg)$/;

/** True when `rest` (a path under config/) is exactly this name's file or folder. */
function exactNameMatch(rest: string, name: string): boolean {
  if (!name) return false;
  if (rest.startsWith(`${name}/`)) return true;
  if (!rest.startsWith(name)) return false;
  const tail = rest.slice(name.length);
  if (CONFIG_EXT.test(tail) && /^\.[a-z0-9]+$/.test(tail)) return true;
  return /^-(client|common|server)\.toml$/.test(tail);
}

/**
 * Does this config file belong to this mod?
 * When the server names an owner, only that owner matches. Otherwise only an exact name does:
 * config/<id>-client|-common|-server.toml, config/<id>.toml (or .json, .json5, .cfg), or anything under config/<id>/.
 * A word that merely appears in the name (create in create_cold_sweat-server.toml) never counts.
 */
export function configPathMatchesMod(
  path: string,
  mod: { id: string; modrinth_slug?: string | null },
  ownerModId?: string | null,
): boolean {
  const id = normPath(mod.id);
  if (!id) return false;
  const owner = ownerModId ? normPath(ownerModId) : '';
  if (owner) return owner === id;
  const slug = mod.modrinth_slug ? normPath(mod.modrinth_slug) : '';
  const rest = normPath(path).replace(/^config\//, '');
  return exactNameMatch(rest, id) || (slug !== '' && exactNameMatch(rest, slug));
}

/** Best-effort mod id from a config path for legacy deep-links. */
export function guessModIdFromConfigPath(path: string): string | null {
  const rest = normPath(path).replace(/^config\//, '');
  const firstSeg = rest.split('/')[0] || '';
  const base = firstSeg.replace(/\.(toml|json|cfg|properties|txt|conf)$/i, '');
  if (!base) return null;
  const head = base.split(/[-_]/)[0] || '';
  return head.length >= 2 ? head : null;
}

export function filterConfigPathsForMod<T extends { path: string; owner_mod_id?: string | null }>(
  files: T[],
  mod: { id: string; modrinth_slug?: string | null },
): T[] {
  return files.filter((f) => configPathMatchesMod(f.path, mod, f.owner_mod_id));
}

function parseErrorCodeAndMessage(err: unknown): { code?: string; serverMessage?: string } {
  if (!(err instanceof ApiError)) return {};
  let code = err.code;
  let serverMessage: string | undefined;
  if (err.body) {
    try {
      const parsed = JSON.parse(err.body) as Record<string, unknown>;
      if (!code && typeof parsed.error === 'string') code = parsed.error;
      if (typeof parsed.message === 'string' && parsed.message.trim()) {
        serverMessage = parsed.message.trim();
      }
    } catch {
      // Ignore non-JSON body.
    }
  }
  return { code, serverMessage };
}

/** Map config API failures into calm, actionable status flags and messages. */
export function configErrorMessage(err: unknown): {
  code?: string;
  message: string;
  isDisabled: boolean;
  isConflict: boolean;
  isOversize: boolean;
} {
  if (err instanceof ApiError) {
    const { code, serverMessage } = parseErrorCodeAndMessage(err);
    if (code === 'mod_config_edit_disabled') {
      return {
        code,
        message: 'Config editing is turned off on this server.',
        isDisabled: true,
        isConflict: false,
        isOversize: false,
      };
    }
    if (code === 'mtime_conflict' || err.status === 409) {
      return {
        code: code ?? 'mtime_conflict',
        message: 'This file changed on disk since you opened it. Reload before saving.',
        isDisabled: false,
        isConflict: true,
        isOversize: false,
      };
    }
    if (code === 'oversize' || err.status === 413) {
      return {
        code: code ?? 'oversize',
        message: 'This file is larger than 512 KB and cannot be saved from WatchTower.',
        isDisabled: false,
        isConflict: false,
        isOversize: true,
      };
    }
    if (code === 'no_backup') {
      return {
        code,
        message: 'No previous config backup is available to undo.',
        isDisabled: false,
        isConflict: false,
        isOversize: false,
      };
    }
    if (err.status === 403 || code === 'capability_required' || code === 'read_only_account') {
      return {
        code,
        message: 'Your account cannot edit mod config files.',
        isDisabled: false,
        isConflict: false,
        isOversize: false,
      };
    }
    if (serverMessage) {
      return { code, message: serverMessage, isDisabled: false, isConflict: false, isOversize: false };
    }
  }
  const copy = errorText(err);
  return {
    message: `${copy.title} ${copy.detail}`,
    isDisabled: false,
    isConflict: false,
    isOversize: false,
  };
}
