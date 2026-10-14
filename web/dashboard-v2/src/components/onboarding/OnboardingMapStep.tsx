import type { JSX } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Activity,
  AlertCircle,
  Archive,
  Boxes,
  Flame,
  LayoutGrid,
  Radio,
  Zap,
  type LucideIcon,
} from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Plate } from '@/components/Plate';
import { readSetupWizard } from '@/features/wizard/persist';
import { openIssueCount } from '@/lib/ops-issues';
import { asRecord, bool, cn, str } from '@/lib/utils';

export type MapBeat = 'overview' | 'issues' | 'rest';

type MapRowProps = {
  icon: LucideIcon;
  label: string;
  body: string;
  badge?: string | null;
  chip?: string | null;
  highlight?: boolean;
};

function MapRow({ icon: Icon, label, body, badge, chip, highlight }: MapRowProps): JSX.Element {
  return (
    <div
      className={cn(
        'flex gap-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3',
        highlight && 'ring-1 ring-primary/30',
      )}
    >
      <div className="flex h-8 w-8 shrink-0 items-center justify-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)]">
        <Icon size={15} className="text-primary" />
      </div>
      <div className="min-w-0 flex-1 space-y-1">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-mono text-xs font-bold text-foreground">{label}</span>
          {badge ? (
            <span className="font-mono text-[0.65rem] tabular-nums text-primary font-semibold">
              {badge}
            </span>
          ) : null}
          {chip ? (
            <span className="border border-border px-1.5 py-0.5 font-mono text-[0.62rem] uppercase tracking-wide text-muted-foreground">
              {chip}
            </span>
          ) : null}
        </div>
        <p className="font-mono text-[0.7rem] leading-relaxed text-muted-foreground">{body}</p>
      </div>
    </div>
  );
}

function useMapData() {
  const peekQ = useQuery({ queryKey: keys.issuesPeek, queryFn: api.issuesPeek, retry: false });
  const opsQ = useQuery({ queryKey: keys.opsCache, queryFn: api.opsCache, retry: false });
  const metaQ = useQuery({ queryKey: keys.overviewMeta, queryFn: api.overviewMeta, retry: false });
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });

  const issueCount = (() => {
    if (peekQ.isSuccess) {
      const n = openIssueCount(peekQ.data);
      if (n > 0) return n;
    }
    if (opsQ.isSuccess) {
      const n = openIssueCount(opsQ.data);
      if (n > 0) return n;
    }
    return null;
  })();

  const meta = asRecord(metaQ.data);
  const scorecard = asRecord(meta.scorecard);
  const gradeWord = str(scorecard.grade_word) || null;
  const crashUnreviewedRaw =
    asRecord(scorecard.crashes).unreviewed ?? asRecord(meta.crash_tldr).unreviewed;
  const crashCount =
    crashUnreviewedRaw != null && Number.isFinite(Number(crashUnreviewedRaw))
      ? Math.max(0, Math.trunc(Number(crashUnreviewedRaw)))
      : null;

  const settings = asRecord(settingsQ.data);
  const showSpark = bool(settings.spark_enabled) || bool(settings.spark_mod_loaded);
  const backupsDeferred = readSetupWizard()?.backupsDeferred === true;

  return { issueCount, gradeWord, crashCount, showSpark, backupsDeferred };
}

function OverviewBeat(): JSX.Element {
  const { gradeWord } = useMapData();

  return (
    <div className="space-y-4">
      <div>
        <span className="wt-meta text-primary font-bold">Check the desk</span>
        <h2 className="mt-1 wt-display text-xl">Your desk is ready. Here&apos;s what to look at.</h2>
      </div>
      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        For a quick health check, start at{' '}
        <strong className="text-foreground font-semibold">Overview</strong>. Grade, vitals, AT A
        GLANCE. Not every card.
      </p>
      <Plate className="p-3 space-y-2 bg-[color:var(--wt-bg1)]">
        <MapRow
          icon={LayoutGrid}
          label="Overview"
          body="Health grade and a one-screen answer before you open the other tabs."
          badge={gradeWord}
          highlight
        />
      </Plate>
    </div>
  );
}

function IssuesBeat(): JSX.Element {
  const { issueCount, crashCount } = useMapData();
  const issueBadge =
    issueCount != null && issueCount > 0
      ? `${issueCount} open`
      : issueCount === 0
        ? 'clear'
        : null;
  const crashBadge =
    crashCount != null && crashCount > 0
      ? `${crashCount} unreviewed`
      : null;

  return (
    <div className="space-y-4">
      <div>
        <span className="wt-meta text-primary font-bold">Fix list</span>
        <h2 className="mt-1 wt-display text-xl">What to fix next</h2>
      </div>
      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        <strong className="text-foreground font-semibold">Issues</strong> is the queue from ongoing
        scans: lag, backups, mods, config. Work top to bottom.
      </p>
      <Plate className="p-3 space-y-2 bg-[color:var(--wt-bg1)]">
        <MapRow
          icon={AlertCircle}
          label="Issues"
          body="Open problems ranked by impact. Ack or suppress when you've handled one."
          badge={issueBadge}
          highlight
        />
        {crashCount != null && crashCount > 0 ? (
          <MapRow
            icon={Flame}
            label="Crashes"
            body="When the JVM died: reports, fix plans, and review state."
            badge={crashBadge}
          />
        ) : (
          <p className="font-mono text-[0.68rem] text-muted-foreground px-1">
            <strong className="text-foreground/80">Crashes</strong> only shows up if a crash report
            has landed.
          </p>
        )}
      </Plate>
    </div>
  );
}

function RestBeat(): JSX.Element {
  const { showSpark, backupsDeferred } = useMapData();

  return (
    <div className="space-y-4">
      <div>
        <span className="wt-meta text-primary font-bold">Additional info</span>
        <h2 className="mt-1 wt-display text-xl">Charts, packs, and proof</h2>
      </div>
      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        These tabs answer follow-up questions after Overview and Issues. Not where you start every
        time.
      </p>
      <Plate className="p-3 space-y-2 bg-[color:var(--wt-bg1)]">
        <MapRow
          icon={Activity}
          label="Live"
          body="TPS, lag, players, memory, CPU. Updates every second."
        />
        <MapRow
          icon={Boxes}
          label="Mods"
          body="Pack details, recent jar changes, and config health."
        />
        <MapRow
          icon={Archive}
          label="Backups"
          body={
            backupsDeferred
              ? 'You skipped this. Find the backup folder when you are ready.'
              : 'Backup status, snapshots, and whether a recent copy exists.'
          }
          chip={backupsDeferred ? 'Set up later' : null}
        />
        <MapRow
          icon={Radio}
          label="Sources"
          body="What feeds the desk, and when Watching and Scanning last ran."
        />
        {showSpark ? (
          <MapRow
            icon={Zap}
            label="Spark"
            body="Lag profiles and comparisons when you need more than the charts."
          />
        ) : null}
      </Plate>
    </div>
  );
}

export function OnboardingMapStep({ beat }: { beat: MapBeat }): JSX.Element {
  if (beat === 'overview') return <OverviewBeat />;
  if (beat === 'issues') return <IssuesBeat />;
  return <RestBeat />;
}
