import { useMemo, useState } from 'react';
import { Badge } from '@/components/ui/badge';
import { Plate } from '../Plate';
import { toTree } from '@/features/mods/mod-graph';
import { bucketLabel, BUCKET_TONE } from '@/features/mods/side';
import type { DepTreeNode, Tone } from '@/features/mods/types';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { cn } from '@/lib/utils';

function toneToSeverity(tone: Tone): WtSeverity {
  if (tone === 'ok') return 'ok';
  if (tone === 'warn') return 'warn';
  if (tone === 'danger') return 'danger';
  if (tone === 'info') return 'info';
  return 'neutral';
}

function TreeNode({
  node,
  depth = 0,
  onSelectMod,
}: {
  node: DepTreeNode;
  depth?: number;
  onSelectMod?: (id: string) => void;
}) {
  const hasChildren = (node.children?.length ?? 0) > 0;
  const [open, setOpen] = useState(depth < 2);
  const modId = node.mod_id;
  const clickable = Boolean(onSelectMod && modId);

  return (
    <div className="font-mono text-xs" style={{ paddingLeft: depth ? depth * 12 : 0 }}>
      <div
        className={cn(
          'flex flex-wrap items-center gap-1.5 py-1',
          clickable && 'cursor-pointer hover:text-primary',
        )}
        onClick={clickable ? () => onSelectMod?.(modId) : undefined}
        role={clickable ? 'button' : undefined}
        tabIndex={clickable ? 0 : undefined}
        onKeyDown={
          clickable
            ? (e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  onSelectMod?.(modId);
                }
              }
            : undefined
        }
      >
        {hasChildren ? (
          <button
            type="button"
            className="h-4 w-4 shrink-0 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] text-[0.6rem] text-muted-foreground"
            aria-expanded={open}
            aria-label={open ? 'Collapse dependency' : 'Expand dependency'}
            onClick={(e) => {
              e.stopPropagation();
              setOpen((v) => !v);
            }}
          >
            {open ? '▾' : '▸'}
          </button>
        ) : (
          <span className="w-4 shrink-0 text-center text-muted-foreground">•</span>
        )}
        <span className="font-bold text-foreground">{node.display_name ?? node.mod_id}</span>
        {node.version ? <span className="text-muted-foreground">{node.version}</span> : null}
        {node.side_score && depth === 0 ? (
          <Badge
            variant="outline"
            className={cn(
              'rounded-none text-[0.58rem] uppercase font-bold',
              wtSeverityBadge(toneToSeverity(BUCKET_TONE[node.side_score] ?? 'neutral')),
            )}
          >
            {bucketLabel(node.side_score)}
          </Badge>
        ) : null}
        {node.is_mcreator ? (
          <Badge variant="outline" className="rounded-none text-[0.58rem] uppercase font-bold border-[color:var(--wt-line)] text-muted-foreground">
            MCreator
          </Badge>
        ) : null}
        {node.loader_hint === 'fabric_in_neoforge_jar' ? (
          <Badge variant="outline" className={cn('rounded-none text-[0.58rem] uppercase font-bold', wtSeverityBadge('warn'))}>
            Fabric jar
          </Badge>
        ) : null}
        {node.mandatory === false ? (
          <Badge variant="outline" className="rounded-none text-[0.58rem] uppercase font-bold border-[color:var(--wt-line)] text-muted-foreground">
            optional
          </Badge>
        ) : null}
      </div>
      {hasChildren && open
        ? node.children.map((c) => (
            <TreeNode key={c.mod_id} node={c} depth={depth + 1} onSelectMod={onSelectMod} />
          ))
        : null}
    </div>
  );
}

export function DeskModDeps({
  modId,
  factsMods,
  onSelectMod,
}: {
  modId: string;
  factsMods: Record<string, unknown>[];
  onSelectMod?: (id: string) => void;
}) {
  const trees = useMemo(() => {
    if (!modId || !factsMods?.length) return null;
    return {
      dependents: toTree(modId, factsMods, 'dependents', 5),
      dependencies: toTree(modId, factsMods, 'dependencies', 5),
    };
  }, [modId, factsMods]);

  if (!modId) return null;

  return (
    <Plate className="space-y-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
      <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
        Dependencies
      </h3>
      {!factsMods.length ? (
        <p className="m-0 font-mono text-xs text-muted-foreground">
          Trees appear after Scanning builds the mod manifest.
        </p>
      ) : (
        <div className="grid gap-4 sm:grid-cols-2">
          <div className="space-y-1.5">
            <p className="m-0 font-mono text-[0.68rem] font-bold uppercase text-[color:var(--wt-text-low)]">
              Needed by
            </p>
            {trees?.dependents?.children?.length ? (
              <TreeNode node={trees.dependents} onSelectMod={onSelectMod} />
            ) : (
              <p className="m-0 font-mono text-xs text-muted-foreground">
                No mods declare a mandatory dependency on this one.
              </p>
            )}
          </div>
          <div className="space-y-1.5">
            <p className="m-0 font-mono text-[0.68rem] font-bold uppercase text-[color:var(--wt-text-low)]">
              Needs
            </p>
            {trees?.dependencies?.children?.length ? (
              <TreeNode node={trees.dependencies} onSelectMod={onSelectMod} />
            ) : (
              <p className="m-0 font-mono text-xs text-muted-foreground">
                No declared dependencies in the report manifest.
              </p>
            )}
          </div>
        </div>
      )}
    </Plate>
  );
}
