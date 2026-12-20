/** Turns a Modrinth changelog (Markdown) into plain lines for the Desk. No HTML is ever produced. */
export function cleanChangelog(md: string, maxLines?: number): string[] {
  const out: string[] = [];
  for (const raw of String(md ?? '').replace(/\r\n?/g, '\n').split('\n')) {
    let line = raw.trim();
    if (!line) continue;
    if (/^[-=*_\s]{3,}$/.test(line)) continue;
    line = line.replace(/!\[[^\]]*\]\([^)]*\)/g, '');
    line = line.replace(/\[([^\]]*)\]\([^)]*\)/g, '$1');
    line = line.replace(/<[^>]*>/g, '');
    const heading = /^#{1,6}\s*(.*)$/.exec(line);
    if (heading) line = heading[1] ?? '';
    else {
      const bullet = /^[-*+]\s+(.*)$/.exec(line);
      if (bullet) line = `• ${bullet[1] ?? ''}`;
    }
    line = line.replace(/\s{2,}/g, ' ').trim();
    if (!line || line === '•') continue;
    out.push(line);
  }
  return maxLines === undefined ? out : out.slice(0, Math.max(0, maxLines));
}
