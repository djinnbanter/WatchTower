export function hexToRgb(hex: string): [number, number, number] {
  const m = hex.trim().match(/^#([0-9a-f]{6})$/i);
  if (!m) throw new Error(`not a 6 digit hex: ${hex}`);
  const n = parseInt(m[1], 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

function channel(v: number): number {
  const s = v / 255;
  return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
}

export function luminance(hex: string): number {
  const [r, g, b] = hexToRgb(hex);
  return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
}

export function ratio(fg: string, bg: string): number {
  const a = luminance(fg);
  const b = luminance(bg);
  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
}

export type TokenMap = Record<string, string>;

export type ParsedTokens = {
  root: TokenMap;
  black: TokenMap;
  light: TokenMap;
  accents: { dark: Record<string, TokenMap>; light: Record<string, TokenMap> };
};

function decls(body: string): TokenMap {
  const out: TokenMap = {};
  for (const m of body.matchAll(/(--[\w-]+|color-scheme)\s*:\s*([^;]+);/g)) {
    if (!(m[1] in out)) out[m[1]] = m[2].trim();
  }
  return out;
}

function merge(into: TokenMap, add: TokenMap): void {
  for (const [k, v] of Object.entries(add)) if (!(k in into)) into[k] = v;
}

export function parseTokens(css: string): ParsedTokens {
  const out: ParsedTokens = { root: {}, black: {}, light: {}, accents: { dark: {}, light: {} } };
  for (const m of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const sel = m[1].trim();
    const map = decls(m[2]);
    let a: RegExpMatchArray | null;
    if (sel === ':root') merge(out.root, map);
    else if (sel === "[data-theme='black']") merge(out.black, map);
    else if (sel === "[data-theme='light']") merge(out.light, map);
    else if ((a = sel.match(/^\[data-accent='(\w+)'\]$/))) out.accents.dark[a[1]] = map;
    else if ((a = sel.match(/^\[data-theme='light'\]\[data-accent='(\w+)'\]$/))) out.accents.light[a[1]] = map;
  }
  return out;
}
