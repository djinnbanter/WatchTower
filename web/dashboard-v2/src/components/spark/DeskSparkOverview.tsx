import { useState } from 'react';
import { Copy } from 'lucide-react';
import { MetaButton } from '@/components/ui/desk';
import { cn } from '@/lib/utils';
import { useNav } from '../../nav';
import {
  array,
  buildOperatorReportMarkdown,
  compositionPieSegments,
  findings,
  gradeGlowTone,
  numeric,
  profileDuration,
  record,
  text,
  topNonPlatformSource,
  type UnknownRecord,
} from '@/features/spark/model';
import { pieSlicesForDesk } from '@/features/spark/desk-charts';
import { DeskPieChart, HashMeter } from '../charts';
import { DeskSparkFrame, SparkVital } from './DeskSparkFrame';

function glowToneClass(tone: ReturnType<typeof gradeGlowTone>): string {
  if (tone === 'danger') return 'text-[color:var(--wt-danger)]';
  if (tone === 'warn') return 'text-[color:var(--wt-warn)]';
  return 'text-[color:var(--wt-ok)]';
}

function glowBorderClass(tone: ReturnType<typeof gradeGlowTone>): string {
  if (tone === 'danger') return 'border-[color:var(--wt-danger)]/35';
  if (tone === 'warn') return 'border-[color:var(--wt-warn)]/35';
  return 'border-[color:var(--wt-ok)]/35';
}

function finiteMetricField(context: UnknownRecord, keys: string[]): number | null {
  for (const key of keys) {
    const raw = context[key];
    if (raw == null || raw === '') continue;
    const value = numeric(raw, NaN);
    if (Number.isFinite(value)) return value;
  }
  return null;
}

export function DeskSparkOverview({
  profile,
  selectedPath,
  setRoute,
}: {
  profile: UnknownRecord;
  selectedPath: string;
  setRoute: ReturnType<typeof useNav>['setRoute'];
}) {
  const context = record(profile.context);
  const verdict = record(profile.verdict ?? record(profile.analysis).verdict);
  const grade = text(verdict.grade, 'analyzed');
  const glow = gradeGlowTone(grade);
  const duration = profileDuration(profile);
  const tps = finiteMetricField(context, ['tps_1m', 'tps']);
  const msptP95 = finiteMetricField(context, ['mspt_p95_1m', 'mspt_p95', 'mspt']);
  const typicalTick = finiteMetricField(context, ['mspt_mean_1m']) ?? msptP95;
  const worstTick5m = finiteMetricField(context, ['mspt_max_5m']);
  const players = finiteMetricField(context, ['players']);
  const datapackCount = array<UnknownRecord>(context.datapacks).filter(
    (row) => text(row.id) !== '_truncated',
  ).length;
  const rows = findings(profile);
  const previewFindings = rows.slice(0, 3);
  const pieSlices = pieSlicesForDesk(compositionPieSegments(context));
  const evidenceSummary = record(profile.evidence_summary);
  const topSource = topNonPlatformSource(profile);
  const [copied, setCopied] = useState(false);
  const hasEvidence = Object.keys(evidenceSummary).length > 0;

  const copyReport = async () => {
    await navigator.clipboard.writeText(buildOperatorReportMarkdown(profile, selectedPath));
    setCopied(true);
    window.setTimeout(() => setCopied(false), 1800);
  };

  const openWorldView = () =>
    setRoute({
      tab: 'spark',
      profile: selectedPath,
      view: 'world',
      finding: undefined,
      source: undefined,
    });

  const evidenceBlocks = (
    <div className="flex flex-col gap-4">
      <div>
        <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
          What happened
        </p>
        <p className="m-0 mt-2 font-mono text-xs leading-relaxed text-foreground">
          {text(evidenceSummary.what_happened)}
        </p>
      </div>
      <div>
        <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
          Why WatchTower says this
        </p>
        <p className="m-0 mt-2 font-mono text-xs leading-relaxed text-foreground">
          {text(evidenceSummary.why_watchtower_says_this)}
        </p>
      </div>
      <div>
        <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
          Do this next
        </p>
        <p className="m-0 mt-2 font-mono text-xs leading-relaxed text-foreground">
          {text(evidenceSummary.do_this_next)}
        </p>
        <MetaButton type="button" className="mt-3 text-xs" onClick={openWorldView}>
          Open World view
        </MetaButton>
      </div>
      <div>
        <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
          What this cannot prove
        </p>
        <p className="m-0 mt-2 font-mono text-xs leading-relaxed text-muted-foreground">
          {text(evidenceSummary.what_this_cannot_prove)}
        </p>
      </div>
    </div>
  );

  const hasAside =
    Boolean(pieSlices.length && hasEvidence) || Boolean(topSource) || previewFindings.length > 0;

  const main = pieSlices.length ? (
    <div>
      <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
        Loaded entities
      </p>
      <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
        Counts of each kind currently loaded. Busy worlds often mean lag risk — not proof they made the
        server lag.
      </p>
      <DeskPieChart className="mt-3" segments={pieSlices} showLegend />
      <MetaButton type="button" className="mt-3 text-xs" onClick={openWorldView}>
        Open World view
      </MetaButton>
    </div>
  ) : hasEvidence ? (
    evidenceBlocks
  ) : (
    <p className="m-0 font-mono text-xs text-muted-foreground">No entity breakdown in this capture.</p>
  );

  return (
    <DeskSparkFrame
      eyebrow="What this profile found"
      title={text(verdict.headline, rows[0]?.title || 'Profile ready to review')}
      status={
        <span
          className={cn(
            'inline-flex border px-2 py-0.5 font-mono text-[10px] uppercase tracking-wide',
            glowBorderClass(glow),
            glowToneClass(glow),
          )}
        >
          {grade}
        </span>
      }
      summary={text(
        verdict.summary,
        'Read the findings below, then try one change and profile again.',
      )}
      action={
        <MetaButton type="button" className="text-xs shrink-0" onClick={() => void copyReport()}>
          <Copy size={12} className="mr-1 inline" />
          {copied ? 'Copied' : 'Copy report'}
        </MetaButton>
      }
      vitals={
        <>
          {tps != null ? (
            <SparkVital
              label="TPS"
              value={tps.toFixed(2)}
              tone={tps < 18 ? 'danger' : tps < 19.5 ? 'warn' : 'ok'}
            />
          ) : null}
          {typicalTick != null ? (
            <SparkVital
              label="Typical tick"
              value={typicalTick.toFixed(2)}
              unit="ms"
              tone={typicalTick > 50 ? 'danger' : typicalTick > 40 ? 'warn' : 'ok'}
            />
          ) : null}
          {msptP95 != null ? (
            <SparkVital
              label="Slow ticks (p95)"
              value={msptP95.toFixed(2)}
              unit="ms"
              tone={msptP95 > 50 ? 'danger' : 'ok'}
            />
          ) : null}
          {worstTick5m != null ? (
            <SparkVital
              label="Worst tick (5 min)"
              value={worstTick5m.toFixed(2)}
              unit="ms"
              tone={worstTick5m > 500 ? 'danger' : 'warn'}
            />
          ) : null}
          {players != null ? (
            <SparkVital label="Players" value={String(Math.round(players))} />
          ) : null}
          <SparkVital
            label="Duration"
            value={duration.toFixed(1)}
            unit="s"
            tone={duration < 20 ? 'warn' : 'default'}
          />
          {datapackCount >= 8 ? (
            <SparkVital label="Datapacks" value={String(datapackCount)} />
          ) : null}
        </>
      }
      main={main}
      aside={hasAside ? (
        <div className="flex flex-col gap-4">
          {pieSlices.length && hasEvidence ? evidenceBlocks : null}
          {topSource ? (
            <div>
              <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                Top mod by time
              </p>
              <h3 className="m-0 mt-1 font-heading text-sm font-bold text-foreground" title={topSource.label}>
                {topSource.label}
              </h3>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                Where time showed up in the sample — not proof this mod made the server lag.
              </p>
              <HashMeter
                className="mt-3"
                value={topSource.ownPct}
                aria-label={`${topSource.label} own percent`}
              />
              {topSource.topLabel ? (
                <div className="mt-3 border border-border bg-[color:var(--wt-bg0)] px-3 py-2">
                  <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">Top step</p>
                  <p className="m-0 mt-1 font-mono text-xs text-foreground">{topSource.topLabel}</p>
                </div>
              ) : null}
              <MetaButton
                type="button"
                className="mt-3 text-xs"
                onClick={() =>
                  setRoute({
                    tab: 'spark',
                    profile: selectedPath,
                    view: 'calls',
                    source: topSource.id,
                    finding: undefined,
                  })
                }
              >
                Jump to call paths
              </MetaButton>
            </div>
          ) : null}
          {previewFindings.length ? (
            <div>
              <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                Top findings
              </p>
              <div className="mt-3 flex flex-col gap-1">
                {previewFindings.map((finding, index) => (
                  <MetaButton
                    key={finding.id}
                    type="button"
                    className="w-full justify-start py-2 px-3 text-left text-xs"
                    onClick={() =>
                      setRoute({
                        tab: 'spark',
                        profile: selectedPath,
                        view: 'findings',
                        finding: finding.id,
                        source: undefined,
                      })
                    }
                  >
                    <span className="mr-2 font-mono text-muted-foreground">{index + 1}</span>
                    <span className="truncate">{finding.title}</span>
                  </MetaButton>
                ))}
              </div>
            </div>
          ) : null}
        </div>
      ) : undefined}
    />
  );
}
