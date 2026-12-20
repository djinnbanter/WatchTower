/**
 * Reads the comment block above a TOML setting or section.
 * Pure text, no imports: the Desk form and the preview server both use it.
 * The Java side (TomlFormModel.extractMeta) follows the same rules.
 */

export type RangeInfo = {
  /** The text after "Range:", as written in the file. */
  text: string;
  min?: string;
  max?: string;
  /** True for "> 1" (the limit itself is not allowed). */
  min_open?: boolean;
  max_open?: boolean;
};

export type SettingNotes = {
  /** Description lines, joined with a line break. */
  comment?: string;
  default?: string;
  range?: RangeInfo;
  allowed?: string[];
  /** Old one-line form: the Default and Range lines joined with " | ". */
  hint?: string;
};

const NUM = '[+-]?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?';
const RANGE_BOTH = new RegExp(`^(${NUM})\\s*~\\s*(${NUM})$`);
const RANGE_ONE = new RegExp(`^(>=|<=|>|<)\\s*(${NUM})$`);

export function parseRange(text: string): RangeInfo {
  const range: RangeInfo = { text };
  const both = RANGE_BOTH.exec(text);
  if (both) {
    range.min = both[1];
    range.max = both[2];
    return range;
  }
  const one = RANGE_ONE.exec(text);
  if (one) {
    const op = one[1]!;
    if (op.startsWith('>')) {
      range.min = one[2];
      if (op.length === 1) range.min_open = true;
    } else {
      range.max = one[2];
      if (op.length === 1) range.max_open = true;
    }
  }
  return range;
}

/** Body of a comment line: the text after "#", trimmed. */
export function commentBody(line: string): string {
  return line.trim().replace(/^#/, '').trim();
}

/** Sort a block of comment bodies into description, default, range and allowed values. */
export function parseNotes(bodies: string[]): SettingNotes {
  const notes: SettingNotes = {};
  const description: string[] = [];
  const legacy: string[] = [];
  for (const body of bodies) {
    const lower = body.toLowerCase();
    if (lower.startsWith('default:')) {
      notes.default = body.slice(8).trim();
      legacy.push(body);
    } else if (lower.startsWith('range:')) {
      notes.range = parseRange(body.slice(6).trim());
      legacy.push(body);
    } else if (lower.startsWith('allowed values:')) {
      const vals = body
        .slice(15)
        .split(',')
        .map((v) => v.trim())
        .filter(Boolean);
      if (vals.length) notes.allowed = vals;
    } else if (body && !/^\.+$/.test(body)) {
      description.push(body);
    }
  }
  if (description.length) notes.comment = description.join('\n');
  if (!notes.default) delete notes.default;
  if (legacy.length) notes.hint = legacy.join(' | ');
  return notes;
}
