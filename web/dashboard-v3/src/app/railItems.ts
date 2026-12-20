import { hrefFor, isPlaceholder } from './pages';
import type { PageDef, PageGroup, PageId } from './pages';

export type RailItem = { id: PageId; label: string; href: string; badge?: number; badgeText?: string; badgeLabel?: string; badgeKind?: 'dot' };
export type RailGroup = { group: PageGroup; items: RailItem[] };

const ORDER: readonly PageGroup[] = ['Watch', 'Fix', 'Server', 'Help'];

export function railItems(
  pages: readonly PageDef[],
  badges: Partial<Record<PageId, number>>,
  crashReports?: number,
): RailGroup[] {
  return ORDER.map((group) => ({
    group,
    items: pages
      .filter((p) => p.group === group && !isPlaceholder(p))
      .map((p) => {
        const item: RailItem = { id: p.id, label: p.label, href: hrefFor(p.id) };
        const n = badges[p.id];
        if (n !== undefined && n > 0) item.badge = n;
        if (item.badge !== undefined) {
          item.badgeKind = 'dot';
          if (p.id === 'crashes' && crashReports !== undefined && crashReports > item.badge) {
            item.badgeLabel = `${p.label}, ${item.badge} ${item.badge === 1 ? 'crash' : 'crashes'}, ${crashReports} reports to look at`;
          } else if (p.id === 'crashes') {
            item.badgeLabel = `${p.label}, ${item.badge} ${item.badge === 1 ? 'crash' : 'crashes'} to look at`;
          } else if (p.id === 'issues') {
            item.badgeLabel = `${p.label}, ${item.badge} open`;
          }
        }
        return item;
      }),
  })).filter((g) => g.items.length > 0);
}

/** The Issues badge. The server's own count leaves the crash card out; older servers send only the other two. */
export function issuesBadge(
  status: { issues_badge_count?: number; needs_you_count?: number; open_issue_count?: number } | undefined,
): number | undefined {
  return status?.issues_badge_count ?? status?.needs_you_count ?? status?.open_issue_count;
}
