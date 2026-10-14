import { Badge } from '@/components/ui/badge';
import { Plate } from '../Plate';
import { humanizeSideSignal } from '@/features/mods/side';
import type { SideSummary, Tone } from '@/features/mods/types';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { cn } from '@/lib/utils';

function toneToSeverity(tone: Tone): WtSeverity {
  if (tone === 'ok') return 'ok';
  if (tone === 'warn') return 'warn';
  if (tone === 'danger') return 'danger';
  if (tone === 'info') return 'info';
  return 'neutral';
}

export function DeskModSideCallout({ summary }: { summary: SideSummary | null }) {
  if (!summary) return null;
  const severity = toneToSeverity(summary.tone);

  return (
    <Plate className="space-y-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3">
      <div className="flex items-center justify-between gap-2">
        <Badge variant="outline" className={cn('text-[0.62rem] uppercase font-bold rounded-none', wtSeverityBadge(severity))}>
          {summary.role}
        </Badge>
        {summary.confidence ? (
          <span className="font-mono text-[0.62rem] text-[color:var(--wt-text-low)]">
            {summary.confidence} confidence
          </span>
        ) : null}
      </div>
      <p className="m-0 font-heading text-xs font-bold text-foreground">{summary.title}</p>
      <p className="m-0 font-mono text-[0.7rem] leading-relaxed text-muted-foreground">{summary.reason}</p>
      {summary.advice ? (
        <p className="m-0 font-mono text-[0.7rem] leading-relaxed text-[color:var(--wt-text-mid)]">{summary.advice}</p>
      ) : null}
      {summary.signals.length ? (
        <div className="flex flex-wrap gap-1.5 pt-1">
          {summary.signals.map((s) => (
            <Badge
              key={s}
              variant="outline"
              className="rounded-none font-mono text-[0.6rem] border-[color:var(--wt-line)] text-[color:var(--wt-text-low)]"
            >
              {humanizeSideSignal(s)}
            </Badge>
          ))}
        </div>
      ) : null}
    </Plate>
  );
}
