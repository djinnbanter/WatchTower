/** Docs page logic that needs no React: menu, search, page lookup and the markdown parser. */

export type WikiPageMeta = { slug: string; title: string };
export type WikiPage = WikiPageMeta & { markdown: string };
export type WikiNavCategory = { id: string; label: string; pages: WikiPageMeta[] };
export type WikiBundle = {
  version: number;
  nav: WikiNavCategory[];
  pages: Record<string, WikiPage>;
};

export const DEFAULT_SLUG = 'Home';
export const ALL_CATEGORY = 'all';

export type Chip = { id: string; label: string; count: number };

export function guideCount(wiki: WikiBundle): number {
  return Object.keys(wiki.pages).length;
}

export function docsLead(count: number): string {
  if (count === 0) return 'No guides are built into this jar.';
  return `${count} ${count === 1 ? 'guide' : 'guides'}, built into this jar.`;
}

export function categoryChips(wiki: WikiBundle): Chip[] {
  return [
    { id: ALL_CATEGORY, label: 'All topics', count: guideCount(wiki) },
    ...wiki.nav.map((c) => ({ id: c.id, label: c.label, count: c.pages.length })),
  ];
}

/** Every page in menu order, then any page the menu does not list. */
function orderedPages(wiki: WikiBundle): WikiPageMeta[] {
  const seen = new Set<string>();
  const out: WikiPageMeta[] = [];
  for (const cat of wiki.nav) {
    for (const p of cat.pages) {
      if (wiki.pages[p.slug] && !seen.has(p.slug)) {
        seen.add(p.slug);
        out.push({ slug: p.slug, title: wiki.pages[p.slug].title });
      }
    }
  }
  for (const page of Object.values(wiki.pages)) {
    if (!seen.has(page.slug)) out.push({ slug: page.slug, title: page.title });
  }
  return out;
}

/** The guides to list: one category (or all), narrowed by a search over title and full text. */
export function filterPages(wiki: WikiBundle, categoryId: string, query: string): WikiPageMeta[] {
  let pages = orderedPages(wiki);
  if (categoryId !== ALL_CATEGORY) {
    const cat = wiki.nav.find((c) => c.id === categoryId);
    if (!cat) return [];
    const slugs = new Set(cat.pages.map((p) => p.slug));
    pages = pages.filter((p) => slugs.has(p.slug));
  }
  const q = query.trim().toLowerCase();
  if (!q) return pages;
  return pages.filter((p) => {
    const page = wiki.pages[p.slug];
    return page.title.toLowerCase().includes(q) || page.markdown.toLowerCase().includes(q);
  });
}

export type GuideGroup = { id: string; label: string; pages: WikiPageMeta[] };

/** The guide list for the Docs page: topic headings in menu order, each with its guides. A search keeps only matching guides and drops empty groups. */
export function groupGuides(wiki: WikiBundle, query: string): GuideGroup[] {
  const matches = new Set(filterPages(wiki, ALL_CATEGORY, query).map((p) => p.slug));
  const placed = new Set<string>();
  const groups: GuideGroup[] = [];
  for (const cat of wiki.nav) {
    const pages = cat.pages
      .filter((p) => wiki.pages[p.slug] && matches.has(p.slug) && !placed.has(p.slug))
      .map((p) => {
        placed.add(p.slug);
        return { slug: p.slug, title: wiki.pages[p.slug].title };
      });
    if (pages.length > 0) groups.push({ id: cat.id, label: cat.label, pages });
  }
  const rest = Object.values(wiki.pages)
    .filter((p) => matches.has(p.slug) && !placed.has(p.slug))
    .map((p) => ({ slug: p.slug, title: p.title }));
  if (rest.length > 0) groups.push({ id: 'more', label: 'More guides', pages: rest });
  return groups;
}

export type Resolved =
  | { kind: 'empty' }
  | { kind: 'missing'; slug: string }
  | { kind: 'page'; page: WikiPage };

/** The page to draw for the wiki= value. Home that is not in the bundle falls back to the first page. */
export function resolvePage(wiki: WikiBundle, slug: string): Resolved {
  const slugs = Object.keys(wiki.pages);
  if (slugs.length === 0) return { kind: 'empty' };
  const want = slug.trim() || DEFAULT_SLUG;
  if (wiki.pages[want]) return { kind: 'page', page: wiki.pages[want] };
  if (want === DEFAULT_SLUG) return { kind: 'page', page: wiki.pages[slugs[0]] };
  return { kind: 'missing', slug: want };
}

export function slugFromWikiLink(raw: string): string {
  return String(raw ?? '').split('#')[0].trim().replace(/\s+/g, '-');
}

export function anchorFromWikiLink(raw: string): string | null {
  const s = String(raw ?? '');
  const at = s.indexOf('#');
  if (at < 0) return null;
  const anchor = s.slice(at + 1).trim();
  return anchor || null;
}

export function headingId(text: string): string {
  return text
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '');
}

/** Only web, mail and in-page links are drawn as links. Anything else shows its text. */
export function safeHref(href: string): string | null {
  const h = href.trim();
  if (/^https?:\/\//i.test(h) || /^mailto:/i.test(h) || /^#/.test(h)) return h;
  return null;
}

export type Inline =
  | { t: 'text'; text: string }
  | { t: 'code'; text: string }
  | { t: 'strong'; text: string }
  | { t: 'em'; text: string }
  | { t: 'wiki'; slug: string; anchor: string | null; label: string }
  | { t: 'link'; href: string; label: string; external: boolean };

const INLINE_RE =
  /\[\[([^\]|]+)(?:\|([^\]]+))?\]\]|`([^`]+)`|\*\*([^*]+)\*\*|\*([^*]+)\*|\[([^\]]+)\]\(([^)]+)\)/g;

/** The words shown for [[Slug]]: the guide's own title when the bundle has it, else the slug with spaces. */
export type TitleOf = (slug: string) => string | undefined;

export function parseInline(text: string, titleOf?: TitleOf): Inline[] {
  return parseInlineWith(text, titleOf);
}

function parseInlineWith(text: string, titleOf?: TitleOf): Inline[] {
  const out: Inline[] = [];
  if (!text) return out;
  const re = new RegExp(INLINE_RE.source, 'g');
  let last = 0;
  let m: RegExpExecArray | null;
  while ((m = re.exec(text)) !== null) {
    if (m.index > last) out.push({ t: 'text', text: text.slice(last, m.index) });
    if (m[1] != null) {
      const raw = m[1].trim();
      out.push({
        t: 'wiki',
        slug: slugFromWikiLink(raw),
        anchor: anchorFromWikiLink(raw),
        label: (m[2] || titleOf?.(slugFromWikiLink(raw)) || raw.split('#')[0].replace(/-/g, ' ')).trim(),
      });
    } else if (m[3] != null) {
      out.push({ t: 'code', text: m[3] });
    } else if (m[4] != null) {
      out.push({ t: 'strong', text: m[4] });
    } else if (m[5] != null) {
      out.push({ t: 'em', text: m[5] });
    } else if (m[6] != null) {
      const href = safeHref(m[7]);
      if (href) out.push({ t: 'link', href, label: m[6], external: /^https?:\/\//i.test(href) });
      else out.push({ t: 'text', text: m[6] });
    }
    last = re.lastIndex;
  }
  if (last < text.length) out.push({ t: 'text', text: text.slice(last) });
  return out;
}

export type Block =
  | { t: 'heading'; level: number; id: string; inline: Inline[] }
  | { t: 'para'; inline: Inline[] }
  | { t: 'hr' }
  | { t: 'quote'; inline: Inline[] }
  | { t: 'code'; lang: string; text: string }
  | { t: 'ul'; items: Inline[][] }
  | { t: 'ol'; items: Inline[][] }
  | { t: 'checklist'; items: { done: boolean; inline: Inline[] }[] }
  | { t: 'table'; head: Inline[][]; rows: Inline[][][] };

function isTableRow(line: string): boolean {
  const t = line.trim();
  return t.startsWith('|') && t.includes('|', 1);
}

function isTableSeparator(line: string): boolean {
  const t = line.trim();
  return t.includes('-') && /^\|?[\s:|-]+\|?$/.test(t);
}

function splitCells(line: string): string[] {
  let t = line.trim();
  if (t.startsWith('|')) t = t.slice(1);
  if (t.endsWith('|')) t = t.slice(0, -1);
  return t.split('|').map((c) => c.trim());
}

const CHECK = /^\s*[-*+]\s+\[[ xX]\]\s/;
const BULLET = /^\s*[-*+]\s/;
const NUMBERED = /^\s*\d+\.\s/;
const RULE = (l: string) => /^[-*_]{3,}\s*$/.test(l) && !l.includes('|');

export function parseBlocks(markdown: string, titleOf?: TitleOf): Block[] {
  const parseInline = (t: string) => parseInlineWith(t, titleOf);
  const lines = (markdown ?? '').replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
  const out: Block[] = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) {
      i++;
      continue;
    }
    if (line.startsWith('```')) {
      const lang = line.slice(3).trim();
      const body: string[] = [];
      i++;
      while (i < lines.length && !lines[i].startsWith('```')) body.push(lines[i++]);
      i++;
      out.push({ t: 'code', lang, text: body.join('\n') });
      continue;
    }
    const h = line.match(/^(#{1,6})\s+(.+)$/);
    if (h) {
      const text = h[2].trim();
      out.push({ t: 'heading', level: h[1].length, id: headingId(text), inline: parseInline(text) });
      i++;
      continue;
    }
    if (RULE(line)) {
      out.push({ t: 'hr' });
      i++;
      continue;
    }
    if (isTableRow(line) && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      const head = splitCells(line).map(parseInline);
      i += 2;
      const rows: Inline[][][] = [];
      while (i < lines.length && isTableRow(lines[i]) && !isTableSeparator(lines[i])) {
        rows.push(splitCells(lines[i]).map(parseInline));
        i++;
      }
      out.push({ t: 'table', head, rows });
      continue;
    }
    if (/^>\s?/.test(line)) {
      const q: string[] = [];
      while (i < lines.length && /^>\s?/.test(lines[i])) q.push(lines[i++].replace(/^>\s?/, ''));
      out.push({ t: 'quote', inline: parseInline(q.join(' ')) });
      continue;
    }
    if (CHECK.test(line)) {
      const items: { done: boolean; inline: Inline[] }[] = [];
      while (i < lines.length && CHECK.test(lines[i])) {
        items.push({ done: /\[[xX]\]/.test(lines[i]), inline: parseInline(lines[i].replace(CHECK, '')) });
        i++;
      }
      out.push({ t: 'checklist', items });
      continue;
    }
    if (BULLET.test(line)) {
      const items: Inline[][] = [];
      while (i < lines.length && BULLET.test(lines[i]) && !CHECK.test(lines[i])) {
        items.push(parseInline(lines[i].replace(BULLET, '')));
        i++;
      }
      out.push({ t: 'ul', items });
      continue;
    }
    if (NUMBERED.test(line)) {
      const items: Inline[][] = [];
      while (i < lines.length && NUMBERED.test(lines[i])) {
        items.push(parseInline(lines[i].replace(NUMBERED, '')));
        i++;
      }
      out.push({ t: 'ol', items });
      continue;
    }
    const para: string[] = [];
    while (
      i < lines.length &&
      lines[i].trim() &&
      !/^\s*#{1,6}\s/.test(lines[i]) &&
      !BULLET.test(lines[i]) &&
      !NUMBERED.test(lines[i]) &&
      !lines[i].startsWith('```') &&
      !RULE(lines[i]) &&
      !/^>\s?/.test(lines[i]) &&
      !(isTableRow(lines[i]) && i + 1 < lines.length && isTableSeparator(lines[i + 1]))
    ) {
      para.push(lines[i++]);
    }
    if (para.length) out.push({ t: 'para', inline: parseInline(para.join(' ')) });
    else i++; // a line that matches no rule must never stall the page
  }
  return out;
}
