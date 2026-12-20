import { useEffect, useMemo, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getBlob, getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireServerFacts, WireSettings, WireSupportCatalog } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { Panel } from '../../kit/Panel';
import { ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { copyText } from '../../lib/copyText';
import type { ComposeStatus, GateReply, Phase, PresetId } from './types';
import {
  DETAIL_KEYS,
  DETAIL_LABELS,
  LIVE_MINUTES_CHOICES,
  NOTE_MAX,
  ROLLUP_HOURS_CHOICES,
  currentLabel,
  customAnswerLine,
  customFromPreset,
  customPayload,
  customSelection,
  estimateCustom,
  leftOutLine,
  packSummaryLine,
  presetLeftOut,
  presetZipped,
} from './custom';
import type { CustomSettings, DetailKey } from './custom';
import { FilePicker } from './FilePicker';
import { KindList } from './KindList';
import type { FileKind } from './picker';
import { summaryLine } from './picker';
import {
  ALWAYS_INCLUDED_FILES,
  ALWAYS_INCLUDED_TAIL,
  COMPOSE_POLL_MS,
  COMPOSE_TIMEOUT_MS,
  COPIED_TOAST,
  LIMITS_CAPTION,
  REDACTION_BODY,
  REDACTION_HEAD,
  SPARK_WHAT,
  SUPPORT_PRESETS,
  WAIT_TIMED_OUT,
  buildCatalog,
  buildLabel,
  composeBlocked,
  discordSummary,
  doneLine,
  gateWarnings,
  packLine,
  packSize,
  serverZipName,
  sizeMeters,
  supportErrorText,
  zipName,
} from './view';
import type { GateWarning } from './view';
import './support.css';

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

export default function SupportPage() {
  const { session } = useSession();
  const qc = useQueryClient();
  const zone = session?.ui_timezone;
  const gate = composeBlocked(session ?? undefined);
  const [presetId, setPresetId] = useState<PresetId>('QUICK');
  const [edit, setEdit] = useState<CustomSettings | null>(null);
  const [picking, setPicking] = useState<FileKind | null>(null);
  /** The Custom card: explicit file lists instead of a preset. Limits come from the Quick preset. */
  const [customMode, setCustomMode] = useState(false);
  const [adjustOpen, setAdjustOpen] = useState(false);
  const [phase, setPhase] = useState<Phase>('idle');
  const [warnings, setWarnings] = useState<GateWarning[]>([]);
  const [done, setDone] = useState<string | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [copy, setCopy] = useState<{ ok: boolean; text: string } | null>(null);
  const [now] = useState(() => Date.now());
  const alive = useRef(true);

  useEffect(() => {
    document.title = 'Support pack, WatchTower';
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  const catQ = useQuery({
    queryKey: KEYS.supportCatalog,
    queryFn: () => getJson<WireSupportCatalog>('/api/support/catalog'),
    retry: false,
  });
  const cat = useMemo(() => buildCatalog(catQ.data), [catQ.data]);
  const c: CustomSettings = edit ?? customFromPreset(cat, customMode ? 'CUSTOM' : presetId);
  const label = customMode ? 'CUSTOM' : currentLabel(cat, presetId, c);
  const preset = SUPPORT_PRESETS.find((p) => p.id === presetId) ?? SUPPORT_PRESETS[0]!;
  const size = useMemo(() => estimateCustom(cat, presetId, c), [cat, presetId, c]);
  const bytes = size?.total ?? null;
  const meter = bytes === null ? null : sizeMeters(bytes);
  const leftOut = useMemo(() => (label === 'CUSTOM' ? [] : presetLeftOut(cat, presetId)), [cat, presetId, label]);
  const busy = phase === 'checking' || phase === 'building';

  /** Any change to what goes in ends the last check and the last build. */
  function reset() {
    setPhase('idle');
    setWarnings([]);
    setDone(null);
    setProblem(null);
    setCopy(null);
  }

  function pickPreset(id: PresetId) {
    if (busy) return;
    setPresetId(id);
    setCustomMode(false);
    setEdit(null);
    reset();
  }

  function pickCustom() {
    if (busy) return;
    setPresetId('QUICK');
    setCustomMode(true);
    setAdjustOpen(true);
    setEdit(null);
    reset();
  }

  function change(patch: Partial<CustomSettings>) {
    if (busy) return;
    setEdit({ ...c, ...patch });
    reset();
  }

  function setDetail(k: DetailKey, on: boolean) {
    change({ details: { ...c.details, [k]: on } });
  }

  function toggleIn(list: string[], item: string, on: boolean): string[] {
    return on ? [...list.filter((x) => x !== item), item] : list.filter((x) => x !== item);
  }

  async function waitForZip(): Promise<ComposeStatus> {
    const start = Date.now();
    while (Date.now() - start < COMPOSE_TIMEOUT_MS) {
      const s = await getJson<ComposeStatus>('/api/reports/status');
      if (s.zip_ready) return s;
      if (!s.running && !s.success) throw new Error(`compose_failed:${s.message ?? ''}`);
      await sleep(COMPOSE_POLL_MS);
      if (!alive.current) throw new Error('left the page');
    }
    throw new Error(WAIT_TIMED_OUT);
  }

  async function build() {
    if (gate.state !== 'ok' || busy) return;
    const override = phase === 'warned';
    setProblem(null);
    setDone(null);
    setCopy(null);
    setPhase(override ? 'building' : 'checking');
    try {
      if (!override) {
        const reply = await postJson<GateReply>('/api/support/quality-gate', customPayload(cat, presetId, c, false, customMode));
        const found = gateWarnings(reply);
        if (found.length > 0) {
          setWarnings(found);
          setPhase('warned');
          return;
        }
      }
      setWarnings([]);
      setPhase('building');
      await postJson('/api/support/compose', customPayload(cat, presetId, c, override, customMode));
      const status = await waitForZip();
      const named = serverZipName(status.zip_path);
      const blob = await getBlob('/api/support/bundle', named ? { path: named } : undefined);
      const name = zipName(status.zip_path, Date.now());
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = name;
      a.click();
      URL.revokeObjectURL(url);
      void qc.invalidateQueries({ queryKey: KEYS.dataSources });
      if (!alive.current) return;
      setDone(doneLine(name, blob.size));
      setPhase('done');
    } catch (e) {
      if (!alive.current) return;
      setProblem(supportErrorText(e));
      setPhase('idle');
    }
  }

  async function copySummary() {
    const [serverFacts, settings] = await Promise.all([
      qc
        .fetchQuery({ queryKey: KEYS.serverFacts, queryFn: () => getJson<WireServerFacts>('/api/server-facts'), staleTime: 60_000 })
        .catch(() => undefined),
      qc.fetchQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), staleTime: 60_000 }).catch(() => undefined),
    ]);
    const text = discordSummary(label, customSelection(c), bytes ?? 0, {
      loader: serverFacts?.loader,
      port: settings?.dashboard_port !== undefined ? String(settings.dashboard_port) : undefined,
    });
    const outcome = await copyText(text);
    if (alive.current) {
      setCopy(outcome === 'copied' ? { ok: true, text: COPIED_TOAST } : null);
    }
  }

  const buttonLabel = buildLabel(phase);
  const disabled = gate.state !== 'ok' || busy || catQ.isPending || !catQ.data;

  return (
    <div className="page sp">
      <header className="t-head">
        <div style={{ minWidth: 0 }}>
          <h1 className="t-title">Support pack</h1>
          <p className="sp-lead">A zip you can send to a mod author, your host or the WatchTower team when you need help.</p>
        </div>
        <Link href="/" className="k-btn k-btn-ghost k-btn-small">
          Back to Overview
        </Link>
      </header>

      {catQ.isPending ? <LoadingState what="the support pack" /> : null}
      {catQ.isError && !catQ.data ? (
        <ErrorState
          error={catQ.error}
          action={
            <Button kind="ghost" small onClick={() => void catQ.refetch()}>
              Try again
            </Button>
          }
        />
      ) : null}

      {catQ.data ? (
        <div className="sp-cols">
          <Panel flush title="Pack" note={packLine(session?.hostname, now, zone)}>
            <div className="sp-step">
              <p className="sp-step-title" id="sp-for">
                What is it for?
                
              </p>
              <div role="radiogroup" aria-labelledby="sp-for" className="sp-presets">
                {SUPPORT_PRESETS.map((p) => (
                  <label key={p.id} className="sp-preset" data-on={p.id === label} title={p.hint}>
                    <input
                      type="radio"
                      name="sp-preset"
                      className="sr-only"
                      checked={p.id === label}
                      disabled={busy}
                      onChange={() => pickPreset(p.id)}
                    />
                    <span className="sp-preset-name">
                      <span className="sp-dot" aria-hidden="true" />
                      {p.label}
                    </span>
                    <span className="sp-preset-size">{presetZipped(cat, p.id)} zipped</span>
                  </label>
                ))}
                <label className="sp-preset" data-on={label === 'CUSTOM'} title="Pick your own logs, crash reports and records.">
                  <input type="radio" name="sp-preset" className="sr-only" checked={label === 'CUSTOM'} disabled={busy} onChange={pickCustom} />
                  <span className="sp-preset-name">
                    <span className="sp-dot" aria-hidden="true" />
                    Custom
                  </span>
                  <span className="sp-preset-size">your own picks</span>
                </label>
              </div>
              <p className="sp-hint">{label === 'CUSTOM' ? (customMode ? 'Custom: tick the logs, crash reports and records you want under Adjust what goes in.' : 'Custom: you changed something under Adjust what goes in. Pick a card to start over.') : preset.hint}</p>
            </div>

            <div className="sp-step sp-privacy">
                <section className="sp-group" aria-labelledby="sp-g-note">
                  <h3 className="sp-group-title" id="sp-g-note">
                    Privacy and a note
                  </h3>
                  <label className="sp-check">
                    <input type="checkbox" checked={c.hidePlayerNames} disabled={busy} onChange={(e) => change({ hidePlayerNames: e.target.checked })} />
                    <span className="sp-check-body">
                      <span>Hide player names</span>
                      <span className="sp-row-meta">Player names are hidden in the files from your server.</span>
                    </span>
                  </label>
                  <label htmlFor="sp-note" className="sp-row-name sp-note-label">
                    Note for whoever reads this (optional)
                  </label>
                  <textarea id="sp-note" className="sp-textarea" rows={3} maxLength={NOTE_MAX} value={c.note} disabled={busy} placeholder="What went wrong, and when it started." onChange={(e) => change({ note: e.target.value })} />
                </section>
  
            </div>

            <div className="sp-step sp-summary">
              <p className="sp-pack-sum">{packSummaryLine(cat, c)}</p>
              <Disclosure summary="Adjust what goes in" open={adjustOpen} onToggle={setAdjustOpen}>
            <div className="sp-parts-wrap">

              <section className="sp-group" aria-labelledby="sp-g-logs">
                <h3 className="sp-group-title" id="sp-g-logs">
                  Logs
                  {size ? <span className="sp-group-size">{packSize(size.logs)}</span> : null}
                </h3>
                <p className="sp-group-help">Logs go in whole, newest first.</p>
                {customMode ? (
                  <KindList cat={cat} kind="log" settings={c} zone={zone} disabled={busy} onChange={(next) => change(next)} />
                ) : (
                  <>
                    <div className="sp-row sp-pick-summary">
                      <p className="sp-pick-sum">{summaryLine(cat, presetId, c, 'log')}</p>
                      <Button kind="ghost" small disabled={busy || cat.logs.length === 0} onClick={() => setPicking('log')}>
                        Choose files
                      </Button>
                    </div>
                    {cat.logs.length === 0 ? <p className="sp-empty">No log files found on this server.</p> : null}
                  </>
                )}
              </section>

              <section className="sp-group" aria-labelledby="sp-g-crash">
                <h3 className="sp-group-title" id="sp-g-crash">
                  Crash reports
                  {size ? <span className="sp-group-size">{packSize(size.crashes)}</span> : null}
                </h3>
                {customMode ? (
                  <KindList cat={cat} kind="crash" settings={c} zone={zone} disabled={busy} onChange={(next) => change(next)} />
                ) : (
                  <>
                    <div className="sp-row sp-pick-summary">
                      <p className="sp-pick-sum">{summaryLine(cat, presetId, c, 'crash')}</p>
                      <Button kind="ghost" small disabled={busy || cat.crashes.length === 0} onClick={() => setPicking('crash')}>
                        Choose files
                      </Button>
                    </div>
                    {cat.crashes.length === 0 ? <p className="sp-empty">No crash reports on disk.</p> : null}
                  </>
                )}
              </section>

              <section className="sp-group" aria-labelledby="sp-g-spark">
                <h3 className="sp-group-title" id="sp-g-spark">
                  Spark profiles
                </h3>
                <label className="sp-check">
                  <input type="checkbox" checked={c.spark} disabled={busy} onChange={(e) => change({ spark: e.target.checked, sparkFiles: [] })} />
                  <span className="sp-check-body">
                    <span>List the Spark profiles by name</span>
                    <span className="sp-row-meta">{SPARK_WHAT}</span>
                  </span>
                </label>
                {c.spark && cat.spark.length > 1 ? (
                  <details className="sp-fold">
                    <summary>{c.sparkFiles.length === 0 ? `All ${cat.spark.length} profiles` : `${c.sparkFiles.length} of ${cat.spark.length} profiles`}. Choose which</summary>
                    <ul className="sp-checks">
                      {cat.spark.map((p) => (
                        <li key={p.name}>
                          <label className="sp-check">
                            <input
                              type="checkbox"
                              checked={c.sparkFiles.length === 0 || c.sparkFiles.includes(p.name)}
                              disabled={busy}
                              onChange={(e) => {
                                const all = cat.spark.map((x) => x.name);
                                const now = c.sparkFiles.length === 0 ? all : c.sparkFiles;
                                const next = toggleIn(now, p.name, e.target.checked);
                                change({ sparkFiles: next.length === all.length ? [] : next });
                              }}
                            />
                            <span className="sp-check-body">
                              <span className="sp-mono">{p.name}</span>
                              <span className="sp-row-meta">{packSize(p.size)}</span>
                            </span>
                          </label>
                        </li>
                      ))}
                    </ul>
                  </details>
                ) : null}
                {c.spark && cat.spark.length === 0 ? <p className="sp-empty">No Spark profiles found.</p> : null}
              </section>

              <section className="sp-group" aria-labelledby="sp-g-hist">
                <h3 className="sp-group-title" id="sp-g-hist">
                  Performance history
                  {size ? <span className="sp-group-size">{packSize(size.history)}</span> : null}
                </h3>
                <div className="sp-row">
                  <label htmlFor="sp-rollups" className="sp-row-name">
                    Summaries
                  </label>
                  <select id="sp-rollups" className="sp-select" value={c.rollupsHours} disabled={busy} onChange={(e) => change({ rollupsHours: Number(e.target.value) })}>
                    <option value={0}>Left out</option>
                    {(ROLLUP_HOURS_CHOICES.includes(c.rollupsHours) || c.rollupsHours === 0 ? ROLLUP_HOURS_CHOICES : [...ROLLUP_HOURS_CHOICES, c.rollupsHours].sort((x, y) => x - y)).map((h) => (
                      <option key={h} value={h}>
                        {h % 24 === 0 ? `Last ${h / 24} ${h === 24 ? 'day' : 'days'}` : `Last ${h} hours`}
                      </option>
                    ))}
                  </select>
                </div>
                <div className="sp-row">
                  <label htmlFor="sp-live" className="sp-row-name">
                    Chart history
                  </label>
                  <select id="sp-live" className="sp-select" value={c.liveMinutes} disabled={busy} onChange={(e) => change({ liveMinutes: Number(e.target.value) })}>
                    <option value={-1}>Left out</option>
                    {(LIVE_MINUTES_CHOICES.includes(c.liveMinutes) || c.liveMinutes <= 0 ? LIVE_MINUTES_CHOICES : [...LIVE_MINUTES_CHOICES, c.liveMinutes].sort((x, y) => x - y)).map((m) => (
                      <option key={m} value={m}>
                        {m % 60 === 0 ? `Last ${m / 60} ${m === 60 ? 'hour' : 'hours'}` : `Last ${m} minutes`}
                      </option>
                    ))}
                    <option value={0}>Everything kept</option>
                  </select>
                </div>
              </section>

              <details className="sp-group sp-fold-group">
                <summary className="sp-group-title">
                  Server details
                  <span className="sp-group-size">{DETAIL_KEYS.filter((k) => c.details[k]).length} of {DETAIL_KEYS.length} on{size ? `, ${packSize(size.details)}` : ''}</span>
                </summary>
                <ul className="sp-checks">
                  {DETAIL_KEYS.map((k) => (
                    <li key={k}>
                      <label className="sp-check">
                        <input type="checkbox" checked={c.details[k]} disabled={busy} onChange={(e) => setDetail(k, e.target.checked)} />
                        <span className="sp-check-body">
                          <span>{DETAIL_LABELS[k].name}</span>
                          <span className="sp-row-meta">{DETAIL_LABELS[k].what}</span>
                        </span>
                      </label>
                    </li>
                  ))}
                </ul>
              </details>


              <p className="sp-always">
                Every pack also has <code>{ALWAYS_INCLUDED_FILES[0]}</code>, <code>{ALWAYS_INCLUDED_FILES[1]}</code> and{' '}
                <code>{ALWAYS_INCLUDED_FILES[2]}</code>: {ALWAYS_INCLUDED_TAIL}
              </p>
            </div>
              </Disclosure>
            </div>
          </Panel>

          <div className="sp-build">
            <Panel title="Build it">
              <div className="sp-buildbody">
                <p className="t-answer sp-answer">{customAnswerLine(label, bytes)}</p>
                {leftOut.length > 0 ? <p className="sp-leftout">{leftOutLine(leftOut.length)}</p> : null}

                {meter ? (
                  <div>
                    <p className="sp-size-head">
                      <span>Zipped size</span>
                      <span className="sp-size-total">{meter.total}</span>
                    </p>
                    <div className="sp-track" role="img" aria-label={meter.aria}>
                      <span className="sp-fill" data-over={meter.over} style={{ width: `${meter.fillPct}%` }} />
                      {meter.ticks.map((t) => (
                        <span key={t.label} className="sp-tick" style={{ left: `${t.pct}%` }} />
                      ))}
                    </div>
                    <div className="sp-ticklabels" aria-hidden="true">
                      {meter.ticks.map((t) => (
                        <span key={t.label} style={{ left: `${t.pct}%` }}>
                          {t.label}
                        </span>
                      ))}
                    </div>
                    <p className="sp-caption">{LIMITS_CAPTION}</p>
                  </div>
                ) : null}

                <p className="sp-redact">
                  <svg aria-hidden="true" width="18" height="18" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="square">
                    <path d="M8 1.5l5.5 2v4c0 3.5-2.4 6-5.5 7c-3.1-1-5.5-3.5-5.5-7v-4z" />
                    <path d="M5.5 8l2 2 3-3.5" />
                  </svg>
                  <span>
                    <strong>{REDACTION_HEAD}</strong>
                    {REDACTION_BODY}
                  </span>
                </p>

                <div className="sp-live" aria-live="polite">
                  {warnings.map((w) => (
                    <div key={w.id} className="sp-warn" role="status">
                      <p className="sp-warn-head">
                        <Tag tone="needs">Check</Tag>
                        <span>{w.head}</span>
                      </p>
                      <p className="sp-warn-body">{w.body}</p>
                    </div>
                  ))}
                  {done ? (
                    <p className="sp-done" role="status">
                      <svg aria-hidden="true" width="18" height="18" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
                        <path d="M4 10.5l4 4 8-9" />
                      </svg>
                      <span>{done}</span>
                    </p>
                  ) : null}
                  {problem ? (
                    <p className="sp-note" data-kind="error" role="alert">
                      {problem}
                    </p>
                  ) : null}
                  {copy ? (
                    <p className="sp-note" data-kind={copy.ok ? 'info' : 'error'} role="status">
                      {copy.text}
                    </p>
                  ) : null}
                </div>

                <div className="sp-actions">
                  <Button onClick={() => void build()} disabled={disabled} title={gate.title}>
                    {buttonLabel}
                  </Button>
                  <Link href="/" className="k-btn k-btn-ghost">
                    Cancel
                  </Link>
                  {gate.line ? <span className="sp-actions-line">{gate.line}</span> : null}
                </div>

                <div>
                  <button type="button" className="sp-quiet" onClick={() => void copySummary()}>
                    {copy?.ok ? 'Copied' : 'Copy a summary for Discord'}
                  </button>
                </div>
              </div>
            </Panel>
          </div>
        </div>
      ) : null}

      {catQ.data ? (
        <FilePicker open={picking !== null} kind={picking ?? undefined} cat={cat} from={presetId} settings={c} zone={zone} now={now} onApply={(next) => change(next)} onClose={() => setPicking(null)} />
      ) : null}
    </div>
  );
}
