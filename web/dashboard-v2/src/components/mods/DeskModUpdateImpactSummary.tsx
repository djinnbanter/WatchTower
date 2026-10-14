import { Badge } from '@/components/ui/badge';
import { Plate } from '../Plate';
import { enrichUpdateImpactForDisplay } from '@/features/mods/update-impact-enrich';
import { VERDICT_LABEL, VERDICT_TONE } from '@/features/mods/side';
import type { Tone } from '@/features/mods/types';
import { updatesImpactSummary, updatesVersionSides } from '@/features/mods/updates-catalog-columns';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { asArray, cn, str } from '@/lib/utils';

function toneToSeverity(tone: Tone): WtSeverity {
  if (tone === 'ok') return 'ok';
  if (tone === 'warn') return 'warn';
  if (tone === 'danger') return 'danger';
  if (tone === 'info') return 'info';
  return 'neutral';
}

function ImpactList({
  title,
  items,
  onSelectMod,
}: {
  title: string;
  items: Record<string, unknown>[];
  onSelectMod?: (id: string) => void;
}) {
  if (!items.length) return null;
  return (
    <div className="space-y-1 pt-1">
      <span className="text-[0.68rem] uppercase font-bold text-[color:var(--wt-text-low)]">{title}</span>
      <ul className="m-0 space-y-1 pl-0 list-none">
        {items.map((item, i) => {
          const id = str(item.mod_id);
          const label = str(item.display_name || item.mod_id);
          const detail = str(item.detail);
          const current = str(item.current);
          const kind = str(item.kind).replace(/_/g, ' ');
          if (!label && !detail && !current && !kind) return null;
          const body = (
            <>
              {label ? <strong className="text-foreground">{label}</strong> : null}
              {current ? ` (${current})` : null}
              {kind ? ` · ${kind}` : null}
              {detail ? `${label || current || kind ? ' · ' : ''}${detail}` : null}
            </>
          );
          return (
            <li key={`${id}-${i}`} className="font-mono text-[0.7rem] text-muted-foreground">
              {id && onSelectMod ? (
                <button
                  type="button"
                  className="text-left hover:text-primary"
                  onClick={() => onSelectMod(id)}
                >
                  {body}
                </button>
              ) : (
                body
              )}
            </li>
          );
        })}
      </ul>
    </div>
  );
}

/** Compact update impact for the Library project page (full changelog lives on update detail). */
export function DeskModUpdateImpactSummary({
  row,
  factsMods,
  onSelectMod,
}: {
  row: Record<string, unknown>;
  factsMods?: Record<string, unknown>[];
  onSelectMod?: (id: string) => void;
}) {
  const enriched = enrichUpdateImpactForDisplay(row, factsMods ?? []);
  const verdict = str(enriched.impact_verdict, 'unknown');
  const sides = updatesVersionSides(enriched);
  const summary = updatesImpactSummary(enriched) || str(enriched.impact_summary);
  const blockers = asArray<Record<string, unknown>>(enriched.blockers);
  const coUpdates = asArray<Record<string, unknown>>(enriched.co_updates);
  const dependents = asArray<Record<string, unknown>>(enriched.dependents);
  const severity = toneToSeverity(VERDICT_TONE[verdict] ?? 'neutral');

  return (
    <Plate className="space-y-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="m-0 font-mono text-xs font-bold uppercase tracking-wider text-[color:var(--wt-text-low)]">
          Update impact
        </h3>
        <Badge
          variant="outline"
          className={cn('rounded-none text-[0.62rem] uppercase font-bold', wtSeverityBadge(severity))}
        >
          {VERDICT_LABEL[verdict] || 'Unknown'}
        </Badge>
      </div>
      {(sides.current || sides.latest) && (
        <p className="m-0 font-mono text-xs text-muted-foreground">
          {sides.current || '—'}
          <span className="mx-1.5">→</span>
          <strong className="text-foreground">{sides.latest || '—'}</strong>
        </p>
      )}
      {summary ? (
        <p className="m-0 font-mono text-xs leading-relaxed text-[color:var(--wt-text-mid)]">{summary}</p>
      ) : null}
      <ImpactList title="Will break / blockers" items={blockers} onSelectMod={onSelectMod} />
      <ImpactList title="Update together" items={coUpdates} onSelectMod={onSelectMod} />
      <ImpactList title="Mods that depend on this" items={dependents} onSelectMod={onSelectMod} />
    </Plate>
  );
}
