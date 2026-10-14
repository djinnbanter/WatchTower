import type { ReactNode } from 'react';
import { DeskModIcon } from '@/components/mods/DeskModIcon';
import { MetaButton } from '@/components/ui/desk';
import type { ShelfSection } from '@/features/mods/pack-tree/roles';
import type { PackGraphNode } from '@/features/mods/pack-tree/types';
import { cn } from '@/lib/utils';

export type DockTab = 'libraries' | 'standalone';

function DockChip({
  node,
  count,
  selected,
  highlighted,
  onPick,
}: {
  node: PackGraphNode;
  count?: number;
  selected: boolean;
  highlighted: boolean;
  onPick: (id: string) => void;
}) {
  return (
    <button
      type="button"
      onClick={() => onPick(node.id)}
      className={cn(
        'inline-flex items-center gap-1.5 border px-2 py-1 font-mono text-[0.68rem]',
        selected
          ? 'border-[color:var(--wt-accent)] text-foreground'
          : highlighted
            ? 'border-[color:color-mix(in_srgb,var(--wt-accent)_50%,var(--wt-line))] text-foreground'
            : 'border-[color:var(--wt-line)] text-[color:var(--wt-text-low)] hover:text-foreground',
      )}
    >
      <DeskModIcon mod={node} name={node.display_name} size={16} className="text-[0.55rem]" />
      <span className="max-w-[10rem] truncate">{node.display_name}</span>
      {count != null ? <span className="text-[color:var(--wt-text-low)]">{count}</span> : null}
    </button>
  );
}

function TabButton({ active, onClick, children }: { active: boolean; onClick: () => void; children: ReactNode }) {
  return (
    <MetaButton
      type="button"
      aria-pressed={active}
      className={cn('px-2.5 py-0.5 text-[0.68rem] font-bold', active && 'border-[color:var(--wt-accent)] text-foreground')}
      onClick={onClick}
    >
      {children}
    </MetaButton>
  );
}

export function PackDock({
  open,
  onOpenChange,
  tab,
  onTabChange,
  libraries,
  usedByCount,
  sections,
  nodeById,
  selectedId,
  highlightIds,
  scanHint,
  onPick,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  tab: DockTab;
  onTabChange: (tab: DockTab) => void;
  libraries: PackGraphNode[];
  usedByCount: Map<string, number>;
  sections: ShelfSection[];
  nodeById: Map<string, PackGraphNode>;
  selectedId: string | null;
  highlightIds: Set<string> | null;
  scanHint: boolean;
  onPick: (id: string) => void;
}) {
  const standaloneCount = sections.reduce((s, x) => s + x.ids.length, 0);
  const show = (next: DockTab) => {
    onTabChange(next);
    onOpenChange(true);
  };

  return (
    <div className="pointer-events-auto border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]/95 shadow-sm backdrop-blur-sm">
      <div className="flex items-center gap-1.5 border-b border-[color:var(--wt-line)] p-1.5">
        <TabButton active={open && tab === 'libraries'} onClick={() => show('libraries')}>
          Libraries · {libraries.length}
        </TabButton>
        <TabButton active={open && tab === 'standalone'} onClick={() => show('standalone')}>
          Standalone · {standaloneCount}
        </TabButton>
        <span className="flex-1" />
        <MetaButton
          type="button"
          aria-expanded={open}
          className="px-2 py-0.5 text-[0.68rem] font-bold"
          onClick={() => onOpenChange(!open)}
        >
          {open ? 'Hide' : 'Show'}
        </MetaButton>
      </div>
      {open ? (
        <div className="max-h-44 space-y-2 overflow-y-auto p-2">
          {tab === 'libraries' ? (
            <>
              <p className="m-0 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
                Shared code other mods need. Click one to see which mods use it.
              </p>
              <div className="flex flex-wrap gap-1.5">
                {libraries.map((n) => (
                  <DockChip
                    key={n.id}
                    node={n}
                    count={usedByCount.get(n.id) ?? 0}
                    selected={selectedId === n.id}
                    highlighted={highlightIds?.has(n.id) ?? false}
                    onPick={onPick}
                  />
                ))}
              </div>
            </>
          ) : (
            <>
              <p className="m-0 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
                Mods that don't need any other installed mod, and that no mod needs.
                {scanHint ? ' Run a Modrinth scan to sort them by category.' : ''}
              </p>
              {sections.map((s) => (
                <div key={s.id} className="space-y-1">
                  <p className="m-0 font-mono text-[0.6rem] font-bold uppercase text-[color:var(--wt-text-low)]">
                    {s.label} · {s.ids.length}
                  </p>
                  <div className="flex flex-wrap gap-1.5">
                    {s.ids.map((id) => {
                      const n = nodeById.get(id);
                      return n ? (
                        <DockChip
                          key={id}
                          node={n}
                          selected={selectedId === id}
                          highlighted={highlightIds?.has(id) ?? false}
                          onPick={onPick}
                        />
                      ) : null;
                    })}
                  </div>
                </div>
              ))}
            </>
          )}
        </div>
      ) : null}
    </div>
  );
}
