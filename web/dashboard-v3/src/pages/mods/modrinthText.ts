/**
 * Reads the Markdown text of a mod's Modrinth page into plain blocks.
 * Hand-written on purpose: no Markdown library, no raw HTML. Images are https only and only when the
 * caller says so; embeds (iframes) turn into links; every other tag is dropped.
 */

export type Span = {
  text: string;
  bold?: boolean;
  italic?: boolean;
  href?: string;
  /** An image. `text` is its alt text; the view draws it only when image loading is on. */
  img?: string;
};
export type Block = {
  type: 'h' | 'p' | 'li' | 'quote' | 'hr' | 'code' | 'table';
  spans: Span[];
  /** Nesting level of a list item, 0 to 3. */
  depth?: number;
  /** Text of a fenced code block. */
  code?: string;
  /** Header cells and body rows of a table. */
  head?: Span[][];
  rows?: Span[][][];
};
export type ParseOptions = {
  /** Show images. Off means each image reads as "Image: alt" and nothing is requested. */
  images?: boolean;
};

/** Lines the About panel shows before "Read more". */
export const ABOUT_LINES = 6;

const ENTITIES: Record<string, string> = { amp: '&', lt: '<', gt: '>', quot: '"', '#39': "'", apos: "'", nbsp: ' ' };

function decode(s: string): string {
  return s.replace(/&(amp|lt|gt|quot|#39|apos|nbsp);/g, (_, k: string) => ENTITIES[k] ?? '');
}

function httpsOnly(raw: string): string | undefined {
  try {
    const u = new URL(raw);
    return u.protocol === 'https:' ? u.toString() : undefined;
  } catch {
    return undefined;
  }
}

const IMG = String.raw`!\[([^\]]*)\]\(((?:[^()\s]|\([^()\s]*\))+)(?:\s+"[^"]*")?\)`;
const INLINE = new RegExp(
  String.raw`\[\s*${IMG}\s*\]\(((?:[^()\s]|\([^()\s]*\))+)(?:\s+"[^"]*")?\)` + // 1-3 image inside a link: alt, src, href
    '|' + IMG + // 4-5 image: alt, src
    String.raw`|\[([^\]]+)\]\(((?:[^()\s]|\([^()\s]*\))+)(?:\s+"[^"]*")?\)` + // 6-7 link
    String.raw`|\*\*([^*]+)\*\*|__([^_]+)__|\*([^*\s][^*]*)\*|` + '`([^`]+)`', // 8 9 bold, 10 italic, 11 code
  'g',
);

function spansOf(line: string, images: boolean): Span[] {
  const out: Span[] = [];
  const push = (s: Span) => {
    if (!s.text && !s.img) return;
    const last = out[out.length - 1];
    const same = last && !last.bold === !s.bold && !last.italic === !s.italic && !last.href && !s.href && !last.img && !s.img;
    if (same) last.text += s.text;
    else out.push(s);
  };
  const image = (alt: string, rawSrc: string, href?: string) => {
    const src = httpsOnly(rawSrc);
    if (!src) return; // http:, data:, javascript: and anything else: dropped
    const text = decode(alt).trim();
    if (images) push({ text, img: src, ...(href ? { href } : {}) });
    else push({ text: text ? `Image: ${text}` : 'Image', ...(href ? { href } : {}) });
  };
  let at = 0;
  for (const m of line.matchAll(INLINE)) {
    push({ text: decode(line.slice(at, m.index)) });
    at = m.index + m[0].length;
    if (m[2] !== undefined) image(m[1]!, m[2], httpsOnly(m[3]!));
    else if (m[5] !== undefined) image(m[4]!, m[5]);
    else if (m[6] !== undefined) {
      const href = httpsOnly(m[7]!);
      push(href ? { text: decode(m[6]), href } : { text: decode(m[6]) });
    } else if (m[8] !== undefined || m[9] !== undefined) push({ text: decode((m[8] ?? m[9])!), bold: true });
    else if (m[10] !== undefined) push({ text: decode(m[10]), italic: true });
    else push({ text: decode(m[11]!) });
  }
  push({ text: decode(line.slice(at)) });
  return out;
}

function attr(tag: string, name: string): string | undefined {
  const m = new RegExp(`\\b${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))`, 'i').exec(tag);
  return m ? (m[1] ?? m[2] ?? m[3]) : undefined;
}

/** Makes a value safe to sit inside Markdown link brackets or parentheses. */
const bracketSafe = (s: string) => s.replace(/[[\]]/g, '');
const parenSafe = (s: string) => s.trim().replace(/\(/g, '%28').replace(/\)/g, '%29').replace(/\s/g, '%20');

/** An embedded frame becomes a link. YouTube gets its watch page; anything else links to its own https address. */
function embedLink(tag: string): string {
  const raw = attr(tag, 'src');
  const src = raw ? httpsOnly(decode(raw.trim().startsWith('//') ? `https:${raw.trim()}` : raw.trim())) : undefined;
  if (!src) return '';
  const yt = /^https:\/\/(?:www\.)?youtube(?:-nocookie)?\.com\/embed\/([\w-]+)/i.exec(src);
  if (yt) return `\n[Watch on YouTube](https://www.youtube.com/watch?v=${yt[1]})\n`;
  return `\n[Open embedded content](${parenSafe(src)})\n`;
}

/** Turns the HTML that Modrinth authors mix into Markdown into Markdown, and drops every other tag. */
function flattenHtml(md: string): string {
  return md
    .replace(/<iframe\b(?:"[^"]*"|'[^']*'|[^>"'])*>(?:\s*<\/iframe>)?/gi, (tag) => embedLink(tag))
    .replace(/<\/iframe>/gi, '')
    .replace(/<img\b(?:"[^"]*"|'[^']*'|[^>"'])*>/gi, (tag) => {
      const src = attr(tag, 'src');
      return src ? `![${bracketSafe(decode(attr(tag, 'alt') ?? ''))}](${parenSafe(decode(src))})` : '';
    })
    .replace(/<a\b([^>]*)>([\s\S]*?)<\/a>/gi, (_, a: string, inner: string) => {
      const href = attr(a, 'href');
      const text = inner.replace(/<(?!img\b)[^>]*>/gi, '').trim();
      return href && text ? `[${text.replace(/\](?!\()/g, '')}](${parenSafe(decode(href))})` : text;
    })
    .replace(/<h([1-6])\b[^>]*>([\s\S]*?)<\/h\1>/gi, (_, n: string, t: string) => `\n${'#'.repeat(Number(n))} ${t.replace(/<[^>]*>/g, '').trim()}\n`)
    .replace(/<(b|strong)\b[^>]*>([\s\S]*?)<\/\1>/gi, '**$2**')
    .replace(/<(i|em)\b[^>]*>([\s\S]*?)<\/\1>/gi, '*$2*')
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/?[a-zA-Z][^>]*>/g, '');
}

const RULE = /^([-*_])(\s*\1){2,}$/;
const SEPARATOR = /^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$/;

function cells(line: string): string[] {
  const t = line.trim().replace(/^\|/, '').replace(/\|$/, '');
  return t.split(/(?<!\\)\|/).map((c) => c.replace(/\\\|/g, '|').trim());
}

/** Lines longer than this are shown as plain text; the inline and tag patterns only ever see short lines. */
export const MAX_LINE = 8000;
const MAX_TEXT = 100_000;

function stripComments(s: string): string {
  let out = '';
  let at = 0;
  for (;;) {
    const open = s.indexOf('<!--', at);
    if (open < 0) return out + s.slice(at);
    out += s.slice(at, open);
    const close = s.indexOf('-->', open + 4);
    if (close < 0) return out;
    at = close + 3;
  }
}

const cache = new Map<string, Block[]>();

/** Parses once per text and option; render code can call it freely. Treat the result as read-only. */
export function parseModrinthText(md: string, opts: ParseOptions = {}): Block[] {
  const key = (opts.images === true ? '1' : '0') + md;
  const hit = cache.get(key);
  if (hit) return hit;
  const blocks = parseUncached(md, opts.images === true);
  if (cache.size >= 8) cache.delete(cache.keys().next().value!);
  cache.set(key, blocks);
  return blocks;
}

function parseUncached(md: string, images: boolean): Block[] {
  const blocks: Block[] = [];
  const lines: string[] = [];
  const plainAt = new Set<number>();
  for (const raw of stripComments(md.slice(0, MAX_TEXT)).split(/\r?\n/)) {
    if (raw.length > MAX_LINE) {
      const text = decode(raw.replace(/<[^>]{0,200}>/g, ' ').replace(/\s+/g, ' ').trim()).slice(0, 4000);
      if (text) {
        plainAt.add(lines.length);
        lines.push(text);
      }
    } else lines.push(...flattenHtml(raw).split('\n'));
  }
  for (let i = 0; i < lines.length; i++) {
    const raw = lines[i]!;
    if (plainAt.has(i)) {
      blocks.push({ type: 'p', spans: [{ text: raw }] });
      continue;
    }
    if (/^\s*```/.test(raw)) {
      const code: string[] = [];
      for (i++; i < lines.length && !/^\s*```/.test(lines[i]!); i++) code.push(lines[i]!);
      const text = code.join('\n').trimEnd();
      if (text) blocks.push({ type: 'code', spans: [], code: text });
      continue;
    }
    const line = raw.trim();
    if (!line) continue;
    if (RULE.test(line)) {
      blocks.push({ type: 'hr', spans: [] });
      continue;
    }
    if (line.includes('|') && i + 1 < lines.length && SEPARATOR.test(lines[i + 1]!.trim()) && lines[i + 1]!.includes('-')) {
      const head = cells(line).map((c) => spansOf(c, images));
      const rows: Span[][][] = [];
      for (i += 2; i < lines.length && lines[i]!.trim() && lines[i]!.includes('|'); i++) rows.push(cells(lines[i]!).map((c) => spansOf(c, images)));
      i--;
      blocks.push({ type: 'table', spans: [], head, rows });
      continue;
    }
    const h = /^#{1,6}\s+(.*)$/.exec(line);
    const q = /^>\s?(.*)$/.exec(line);
    const li = /^(?:[-*+]|\d+\.)\s+(.*)$/.exec(line);
    const type: Block['type'] = h ? 'h' : q ? 'quote' : li ? 'li' : 'p';
    const spans = spansOf(h ? h[1]! : q ? q[1]! : li ? li[1]! : line, images);
    if (spans.length === 0) continue;
    const block: Block = { type, spans };
    if (li) block.depth = Math.min(3, Math.floor((/^\s*/.exec(raw)![0].replace(/\t/g, '  ').length) / 2));
    blocks.push(block);
  }
  return blocks;
}

/** The blocks the About panel shows, and how many wait behind "Read more". */
export function aboutLines(blocks: Block[], expanded: boolean): { shown: Block[]; hidden: number } {
  if (expanded || blocks.length <= ABOUT_LINES) return { shown: blocks, hidden: 0 };
  return { shown: blocks.slice(0, ABOUT_LINES), hidden: blocks.length - ABOUT_LINES };
}
