import { lazy, startTransition, Suspense, useEffect, useRef, useState, type FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ExternalLink, FlaskConical, RefreshCw } from 'lucide-react';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { Badge } from '@/components/ui/badge';
import { MetaButton } from '@/components/ui/desk';
import { cn } from '@/lib/utils';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import { useNav } from '../nav';
import {
  profileSummaries,
  record,
  text,
  unwrapProfile,
} from '@/features/spark/model';
import {
  pickDefaultSparkPath,
  sparkProfileMissing,
  normalizeSparkView,
  SPARK_VIEWS,
  type SparkViewId,
} from '@/features/spark/desk-route';
import { shortProfileLabel } from '@/features/spark/desk-spark-jobs';
import {
  SparkSources,
  SparkTechnical,
  SparkTimeline,
  SparkWorld,
} from '@/components/spark/DeskSparkPanels';
import { DeskCompare } from '@/components/spark/DeskCompare';
import { DeskSparkFindings } from '@/components/spark/DeskSparkFindings';
import { DeskSparkOverview } from '@/components/spark/DeskSparkOverview';
import { HeroTabNav } from '@/ui/patterns';

const DeskCallTree = lazy(() =>
  import('./spark/DeskCallTree').then((m) => ({ default: m.DeskCallTree })),
);

const DeskChunkMap = lazy(() =>
  import('./spark/DeskChunkMap').then((m) => ({ default: m.DeskChunkMap })),
);

const CAPTURE_COMMAND = '/spark profiler start --timeout 60';

const SPARK_TAB_LABELS: Record<SparkViewId, string> = {
  overview: 'Overview',
  findings: 'Findings',
  world: 'World & Dims',
  map: 'Chunk Map',
  sources: 'Mod Sources',
  timeline: 'Timeline',
  calls: 'Call Tree',
  technical: 'Technical',
  compare: 'Compare',
};

function ErrorPlate({ title, detail }: { title: string; detail?: string }) {
  return (
    <Plate className="p-8 text-center bg-[color:var(--wt-bg1)]">
      <p className="m-0 font-heading text-sm font-bold text-foreground">{title}</p>
      {detail ? (
        <p className="m-0 mt-2 font-mono text-xs text-muted-foreground">{detail}</p>
      ) : null}
    </Plate>
  );
}

function sparkResultPath(result: Record<string, unknown>): string {
  return text(result.source_path ?? result.profile_path ?? record(result.profile).source_path);
}

export function Spark() {
  const { params, setRoute } = useNav();
  const queryClient = useQueryClient();
  const fileRef = useRef<HTMLInputElement>(null);
  const [importUrl, setImportUrl] = useState('');
  const [ingestBusy, setIngestBusy] = useState(false);
  const [ingestStatus, setIngestStatus] = useState('');
  const [ingestError, setIngestError] = useState(false);

  const sparkQ = useQuery({
    queryKey: keys.sparkProfiles,
    queryFn: api.sparkProfiles,
    retry: false,
  });
  const index = record(sparkQ.data);
  const profiles = profileSummaries(index);
  const readyPaths = profiles.filter((p) => p.status === 'ready').map((p) => p.sourcePath);
  const requested = params.profile || '';
  const defaultPath = pickDefaultSparkPath(text(index.report_profile_path), readyPaths);
  const missing = sparkProfileMissing(requested, profiles.map((p) => p.sourcePath));
  const selectedPath = missing ? '' : requested || defaultPath;
  const view = normalizeSparkView(params.view);

  useEffect(() => {
    if (!sparkQ.isSuccess || requested || !defaultPath) return;
    setRoute({ tab: 'spark', profile: defaultPath, view }, true);
  }, [defaultPath, requested, sparkQ.isSuccess, view, setRoute]);

  const profileQ = useQuery({
    queryKey: keys.sparkProfile(selectedPath),
    queryFn: () => api.sparkProfile(selectedPath),
    enabled: Boolean(selectedPath) && !missing,
    retry: false,
  });
  const profile = unwrapProfile(profileQ.data);
  const viewerUrl = text(profile.spark_viewer_url ?? record(profile.links).viewer);

  const sparkEnabled = index.spark_enabled !== false && index.enabled !== false;
  const profileLoadFailed = missing || (Boolean(selectedPath) && profileQ.isError);
  const showWorkspace =
    sparkQ.isSuccess &&
    sparkEnabled &&
    profiles.length > 0 &&
    !profileLoadFailed &&
    Boolean(selectedPath);

  const refresh = () => {
    void Promise.all([sparkQ.refetch(), selectedPath ? profileQ.refetch() : Promise.resolve()]);
  };

  const selectProfile = (path: string) => {
    setRoute({ tab: 'spark', profile: path, view, finding: undefined, source: undefined });
  };

  const selectView = (id: SparkViewId) => {
    startTransition(() => {
      setRoute({
        tab: 'spark',
        profile: selectedPath,
        view: id,
        finding: id === 'findings' ? params.finding : undefined,
        source: id === 'calls' ? params.source : undefined,
      });
    });
  };

  const afterIngest = async (result: Record<string, unknown>, successLabel: string) => {
    const path = sparkResultPath(result);
    for (const queryKey of invalidate.afterSparkImport) {
      await queryClient.invalidateQueries({ queryKey });
    }
    if (path) {
      await queryClient.invalidateQueries({ queryKey: keys.sparkProfile(path) });
      setRoute({
        tab: 'spark',
        profile: path,
        view: 'overview',
        finding: undefined,
        source: undefined,
      });
    }
    if (result.preview === true || result.simulated === true) {
      setIngestError(false);
      setIngestStatus('Preview mapped this URL onto a fixture profile.');
    } else {
      setIngestError(false);
      setIngestStatus(successLabel);
    }
  };

  const importProfile = async (url: string) => {
    if (!url.trim()) return;
    setIngestBusy(true);
    setIngestStatus('');
    setIngestError(false);
    try {
      const result = record(await api.importSparkProfile(url.trim()));
      await afterIngest(result, 'Imported');
      setImportUrl('');
    } catch (error) {
      setIngestError(true);
      setIngestStatus(error instanceof Error ? error.message : String(error));
      throw error;
    } finally {
      setIngestBusy(false);
    }
  };

  const uploadProfile = async (file: File) => {
    if (!file.size) return;
    setIngestBusy(true);
    setIngestStatus('');
    setIngestError(false);
    try {
      const result = record(await api.uploadSparkProfile(file));
      await afterIngest(result, 'Uploaded');
      if (fileRef.current) fileRef.current.value = '';
    } catch (error) {
      setIngestError(true);
      setIngestStatus(error instanceof Error ? error.message : String(error));
      throw error;
    } finally {
      setIngestBusy(false);
    }
  };

  const submitImport = (event: FormEvent) => {
    event.preventDefault();
    void importProfile(importUrl);
  };

  return (
    <DeskPage>
      <PageHeader
        group="Triage"
        title="Spark"
        sub="Lag proof from a saved capture."
        aside={
          sparkQ.isSuccess && sparkEnabled ? (
            <div className="flex flex-wrap items-center justify-end gap-2">
              <form className="flex items-center gap-1" onSubmit={submitImport}>
                <input
                  type="url"
                  value={importUrl}
                  onChange={(e) => setImportUrl(e.target.value)}
                  placeholder="spark.lucko.me URL"
                  aria-label="Spark profile URL"
                  disabled={ingestBusy}
                  className="w-[min(18rem,42vw)] border border-border bg-[color:var(--wt-bg1)] px-2.5 py-1 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:border-primary focus:outline-none disabled:opacity-60"
                />
                <MetaButton
                  type="submit"
                  className="text-xs"
                  disabled={ingestBusy || !importUrl.trim()}
                >
                  Import
                </MetaButton>
              </form>
              <input
                ref={fileRef}
                type="file"
                accept=".sparkprofile,application/octet-stream"
                className="sr-only"
                disabled={ingestBusy}
                onChange={(e) => {
                  const file = e.target.files?.[0];
                  if (file) void uploadProfile(file);
                }}
              />
              <MetaButton
                type="button"
                className="text-xs"
                disabled={ingestBusy}
                onClick={() => fileRef.current?.click()}
              >
                Upload
              </MetaButton>
              {ingestStatus ? (
                <span
                  role="status"
                  className={cn(
                    'font-mono text-xs',
                    ingestError
                      ? 'text-destructive'
                      : ingestStatus.startsWith('Preview')
                        ? 'text-muted-foreground'
                        : 'text-[color:var(--wt-ok)]',
                  )}
                >
                  {ingestStatus}
                </span>
              ) : null}
              <select
                value={selectedPath}
                onChange={(e) => selectProfile(e.target.value)}
                className="border border-border bg-[color:var(--wt-bg1)] px-2.5 py-1 font-mono text-xs text-foreground focus:border-primary focus:outline-none"
                aria-label="Spark profile"
              >
                {profiles.map((p) => (
                  <option key={p.sourcePath} value={p.sourcePath}>
                    {shortProfileLabel(p.sourceFile)}
                    {p.status && p.status !== 'ready' ? ` · ${p.status}` : ''}
                  </option>
                ))}
              </select>
              <MetaButton
                type="button"
                className="text-xs"
                onClick={refresh}
                disabled={sparkQ.isFetching || profileQ.isFetching || ingestBusy}
              >
                <RefreshCw
                  size={12}
                  className={cn('mr-1 inline', (sparkQ.isFetching || profileQ.isFetching) && 'animate-spin')}
                />
                Refresh
              </MetaButton>
              {viewerUrl ? (
                <a
                  href={viewerUrl}
                  target="_blank"
                  rel="noreferrer"
                  className="inline-flex items-center gap-1 font-mono text-xs text-muted-foreground hover:text-foreground"
                >
                  Spark viewer <ExternalLink size={12} />
                </a>
              ) : null}
            </div>
          ) : undefined
        }
      />

      <Plate
        role="status"
        className="flex flex-wrap items-center gap-2.5 border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,var(--wt-bg1))] px-4 py-2.5"
      >
        <FlaskConical size={14} className="shrink-0 text-[color:var(--wt-warn)]" aria-hidden />
        <Badge
          variant="outline"
          className="font-mono text-[0.65rem] uppercase font-bold text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]"
        >
          Alpha
        </Badge>
        <p className="m-0 font-heading text-xs font-bold text-foreground">This Spark workspace is still alpha</p>
      </Plate>

      {sparkQ.isError ? <ErrorPlate title="Could not load Spark" /> : null}

      {sparkQ.isSuccess && !sparkEnabled ? (
        <Plate className="p-8 bg-[color:var(--wt-bg1)]">
          <p className="m-0 font-heading text-sm font-bold text-foreground">Install and enable Spark, then capture</p>
          <p className="m-0 mt-2 max-w-[52ch] font-mono text-xs leading-relaxed text-muted-foreground">
            Spark profiles show where server time went during lag. Capture a short profile while ticks are slow, then
            return here to read it.
          </p>
          <code className="mt-4 block border border-border bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-xs text-foreground">
            {CAPTURE_COMMAND}
          </code>
        </Plate>
      ) : null}

      {sparkQ.isSuccess && sparkEnabled && profiles.length === 0 ? (
        <ErrorPlate title="No profiles yet" />
      ) : null}

      {sparkQ.isSuccess && sparkEnabled && profiles.length > 0 && profileLoadFailed ? (
        <ErrorPlate
          title="Could not load profile"
          detail={
            missing
              ? 'This URL does not match a profile in the index. Pick another from the list.'
              : profileQ.error instanceof Error
                ? profileQ.error.message
                : 'The profile request failed.'
          }
        />
      ) : null}

      {showWorkspace ? (
        <>
          <div className="overflow-x-auto">
            <HeroTabNav
              layoutGroupId="spark-section"
              aria-label="Spark workspace views"
              items={SPARK_VIEWS.map((id) => ({ id, label: SPARK_TAB_LABELS[id] }))}
              value={view}
              onChange={(id) => selectView(id as SparkViewId)}
              stretch
              embedded
              size="sm"
              scroll
            />
          </div>

          {profileQ.isPending || (profileQ.isFetching && !profileQ.data) ? (
            <Plate className="p-8 text-center bg-[color:var(--wt-bg1)]">
              <p className="m-0 font-mono text-xs text-muted-foreground">Loading profile…</p>
            </Plate>
          ) : null}

          {profileQ.isSuccess ? (
            <div className="flex min-h-0 min-w-0 flex-1 flex-col">
              {view === 'overview' ? (
                <DeskSparkOverview profile={profile} selectedPath={selectedPath} setRoute={setRoute} />
              ) : null}
              {view === 'findings' ? (
                <DeskSparkFindings
                  profile={profile}
                  selectedPath={selectedPath}
                  findingParam={params.finding}
                  setRoute={setRoute}
                />
              ) : null}
              {view === 'world' ? <SparkWorld profile={profile} /> : null}
              {view === 'sources' ? (
                <SparkSources
                  profile={profile}
                  selectedPath={selectedPath}
                  setRoute={setRoute}
                  ingestBusy={ingestBusy}
                  onImport={importProfile}
                  onUpload={uploadProfile}
                />
              ) : null}
              {view === 'timeline' ? <SparkTimeline profile={profile} /> : null}
              {view === 'technical' ? <SparkTechnical profile={profile} /> : null}
              {view === 'calls' ? (
                <Suspense
                  fallback={(
                    <Plate className="p-8 text-center bg-[color:var(--wt-bg1)]">
                      <p className="m-0 font-mono text-xs text-muted-foreground">Loading call tree…</p>
                    </Plate>
                  )}
                >
                  <DeskCallTree
                    profile={profile}
                    profilePath={selectedPath}
                    initialSource={params.source}
                  />
                </Suspense>
              ) : null}
              {view === 'map' ? (
                <Suspense
                  fallback={(
                    <Plate className="p-8 text-center bg-[color:var(--wt-bg1)]">
                      <p className="m-0 font-mono text-xs text-muted-foreground">Loading chunk map…</p>
                    </Plate>
                  )}
                >
                  <DeskChunkMap profile={profile} />
                </Suspense>
              ) : null}
              {view === 'compare' ? (
                <DeskCompare profile={profile} currentPath={selectedPath} profiles={profiles} />
              ) : null}
            </div>
          ) : null}
        </>
      ) : null}
    </DeskPage>
  );
}
