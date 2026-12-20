import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireLive, WireOpsCache, WirePlayers, WirePlayersWeek, WireSamples } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Chip } from '../../kit/Chip';
import { ChartTable } from '../../kit/charts/ChartTable';
import { useFirstDraw } from '../../kit/charts/frame';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { pageState } from '../../kit/pageState';
import { Panel } from '../../kit/Panel';
import { LoadingState } from '../../kit/States';
import { Vital } from '../../kit/Vital';
import { PlayerTabs } from './PlayerTabs';
import { Tag } from '../../kit/Tag';
import { JoinsLeaves } from './JoinsLeaves';
import { PlayerRow } from './PlayerRow';
import {
  FOOTER_NOTE,
  applyRoster,
  buildPlayersView,
  probeAvatarGate,
  RETRY_AFTER_MS,
  isAvatarUuid,
  type AvatarGate,
  type Filter,
  type Sort,
} from './view';
import './players.css';

const FILTERS: { id: Filter; label: string }[] = [
  { id: 'on', label: 'On now' },
  { id: 'all', label: 'Everyone' },
  { id: 'cant', label: "Can't join" },
];

const SORTS: { id: Sort; label: string }[] = [
  { id: 'seen', label: 'Last seen' },
  { id: 'name', label: 'Name, A to Z' },
  { id: 'play', label: 'Most playtime' },
  { id: 'ping', label: 'Highest ping' },
];

const probe = (url: string) => fetch(url, { credentials: 'include' });

function Hourly({ view }: { view: ReturnType<typeof buildPlayersView> }) {
  const { bars, aria } = view.hourly;
  const { animate, onEnd } = useFirstDraw(bars);
  const rows = bars.map((b) => ({ hour: `${String(b.hour).padStart(2, '0')}:00`, players: b.value ?? 0 }));
  return (
    <div className="pl-hourly">
      <div role="img" aria-label={aria}>
        <div className="pl-bars">
          {bars.map((b, i) => (
            <span
              key={b.hour}
              className={`pl-bar${b.now ? ' pl-bar-now' : ''}${b.value === null ? ' pl-bar-empty' : ''}${animate ? ' pl-bar-grow' : ''}`}
              style={{ height: b.value === null ? undefined : `${Math.round(b.pct * 1.04)}px`, animationDelay: animate ? `${i * 20}ms` : undefined }}
              onAnimationEnd={i === bars.length - 1 ? onEnd : undefined}
            />
          ))}
        </div>
        <div aria-hidden="true" className="pl-bar-labels">
          {bars.map((b) => (
            <span key={b.hour} className={b.now ? 'pl-bar-lab-now' : undefined}>{b.label}</span>
          ))}
        </div>
      </div>
      <p aria-hidden="true" className="pl-key pl-key-hourly">
        <span><span className="pl-sw pl-sw-played" />Players each hour today</span>
        <span><span className="pl-sw pl-sw-live" />{view.nowKey}</span>
      </p>
      <ChartTable caption="Players each hour today" columns={[{ key: 'hour', header: 'Hour' }, { key: 'players', header: 'Players', numeric: true }]} rows={rows} />
    </div>
  );
}

export default function PlayersPage() {
  const { session } = useSession();
  const tz = session?.ui_timezone;

  const [tab, setTab] = useState<'roster' | 'events'>('roster');
  const [filter, setFilter] = useState<Filter>('on');
  const [sort, setSort] = useState<Sort>('seen');
  const [query, setQuery] = useState('');
  const [openKey, setOpenKey] = useState<string | null>(null);
  const [reveal, setReveal] = useState<string | null>(null);

  useEffect(() => {
    document.title = 'Players, WatchTower';
  }, []);

  const playersQ = useQuery({
    queryKey: KEYS.players,
    queryFn: () => getJson<WirePlayers>('/api/players'),
    refetchInterval: POLL.live,
  });
  const weekQ = useQuery({
    queryKey: KEYS.playersWeek,
    queryFn: () => getJson<WirePlayersWeek>('/api/players/week'),
    refetchInterval: POLL.page,
  });
  const liveQ = useQuery({
    queryKey: KEYS.live,
    queryFn: () => getJson<WireLive>('/api/live'),
    refetchInterval: POLL.live,
  });
  const samplesQ = useQuery({
    queryKey: KEYS.samplesDay,
    queryFn: () => getJson<WireSamples>('/api/samples', { minutes: '1440', max_points: '288' }),
    refetchInterval: POLL.page,
  });
  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    refetchInterval: POLL.page,
  });

  const dir = playersQ.data?.player_directory;
  const week = weekQ.data;

  // The week's own clock is "now", so every number on the page was read at the same moment.
  const nowMs = useMemo(() => {
    const t = Math.max(Date.parse(week?.generated_at ?? '') || 0, Date.parse(dir?.scanned_at ?? '') || 0);
    return t > 0 ? t : Date.now();
  }, [week?.generated_at, dir?.scanned_at]);

  const view = useMemo(
    () =>
      buildPlayersView({
        dir,
        week,
        clinic: opsQ.data?.join_clinic?.entries,
        samples: samplesQ.data?.players,
        maxPlayers: liveQ.data?.latest?.max_players,
        nowMs,
        tz,
      }),
    [dir, week, opsQ.data, samplesQ.data, liveQ.data, nowMs, tz],
  );

  const probeUuid = view.roster.find((r) => isAvatarUuid(r.uuid))?.uuid;
  const gateQ = useQuery({
    queryKey: KEYS.avatarGate,
    enabled: Boolean(probeUuid),
    queryFn: () => probeAvatarGate(probeUuid as string, probe),
    staleTime: Infinity,
    refetchInterval: (q) => (q.state.data === 'unknown' ? RETRY_AFTER_MS : false),
  });
  const gate: AvatarGate = gateQ.data ?? 'unknown';

  const shown = useMemo(() => applyRoster(view.roster, { filter, query, sort }), [view.roster, filter, query, sort]);

  useEffect(() => {
    if (!reveal) return;
    const el = document.getElementById(`pl-row-${reveal}`);
    if (el) {
      el.scrollIntoView({ block: 'start' });
      el.querySelector<HTMLButtonElement>('.pl-row')?.focus({ preventScroll: true });
      setReveal(null);
    }
  }, [reveal, shown, tab]);

  const state = pageState({
    pending: playersQ.isPending,
    failed: playersQ.isError && !playersQ.data,
    hasData: Boolean(playersQ.data),
  });

  function showCant() {
    const target = view.cantFirst;
    if (!target) return;
    setTab('roster');
    setFilter('cant');
    setQuery('');
    setOpenKey(target.key);
    setReveal(target.key);
  }

  function pickFilter(next: Filter) {
    setFilter(next);
    setOpenKey(null);
  }

  const jumpName = view.cantFirst?.name ?? '';

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Players</h1>
        {view.cantCount > 0 ? (
          <span className="pl-jump">
            {view.cantCount === 1 ? "1 player can't join." : `${view.cantCount} players can't join.`}{' '}
            <button type="button" className="pl-link" onClick={showCant}>
              See why {jumpName} can't join
            </button>
          </span>
        ) : null}
      </header>

      {state === 'loading' ? <LoadingState what="players" /> : null}
      {state === 'error' ? (
        <ErrorPanel what="Players" asked="the player list" error={playersQ.error} onRetry={() => { void playersQ.refetch(); void weekQ.refetch(); }} />
      ) : null}

      {state === 'ready' || state === 'empty' ? (
        <>
          <Panel
            flush
            level={2}
            title={
              <span className="pl-now-title">
                {view.cantCount > 0 ? <Tag tone="needs">{view.cantCount} can't join</Tag> : null}
                <span>Right now</span>
              </span>
            }
            note={view.peakMeta || undefined}
          >
            <div className="pl-now">
              <div className="pl-now-left">
                <p className="pl-headline" data-answer="1">{view.headline}</p>
                <div className="pl-kpis">
                  {view.kpis.map((k) => (
                    <Vital key={k.k} label={k.k} value={k.v} note={k.sub || undefined} />
                  ))}
                </div>
                {view.cantCount > 0 ? (
                  <div className="pl-now-btn">
                    <Button kind="ghost" onClick={showCant}>See why {jumpName} can't join</Button>
                  </div>
                ) : null}
              </div>
              <Hourly view={view} />
            </div>
          </Panel>

          <div className="pl-main">
            <PlayerTabs
              label="Show"
              idPrefix="pl"
              value={tab}
              onChange={(id) => setTab(id === 'events' ? 'events' : 'roster')}
              items={[
                { id: 'roster', label: 'Players', count: view.tabCounts.players, panelId: 'pl-panel' },
                { id: 'events', label: 'Joins and leaves', count: view.tabCounts.events, panelId: 'pl-panel' },
              ]}
            />

            <div id="pl-panel" role="tabpanel" aria-labelledby={`pl-tab-${tab}`}>
              {tab === 'roster' ? (
                <Panel flush>
                  <div className="pl-tools">
                    <div role="group" aria-label="Filter players" className="pl-filters">
                      {FILTERS.map((f) => (
                        <Chip key={f.id} selected={filter === f.id} onClick={() => pickFilter(f.id)}>
                          {f.label} <span className="pl-count">{view.counts[f.id]}</span>
                        </Chip>
                      ))}
                    </div>
                    <label className="pl-search">
                      <span className="sr-only">Search players</span>
                      <svg aria-hidden="true" width="15" height="15" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
                        <path d="M7 2a5 5 0 1 1 0 10A5 5 0 0 1 7 2z M11 11l3.5 3.5" />
                      </svg>
                      <input type="search" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="Name or UUID" />
                    </label>
                    <label className="pl-sort">
                      Sort
                      <select value={sort} onChange={(e) => setSort(e.target.value as Sort)}>
                        {SORTS.map((s) => (
                          <option key={s.id} value={s.id}>{s.label}</option>
                        ))}
                      </select>
                    </label>
                  </div>

                  <div aria-hidden="true" className="pl-cols">
                    <span>Player</span>
                    <span>Where</span>
                    <span>Ping</span>
                    <span className="pl-r">Playtime</span>
                    <span className="pl-r">Last seen</span>
                    <span />
                  </div>

                  {shown.length > 0 ? (
                    <ul className="pl-list">
                      {shown.map((e) => (
                        <PlayerRow
                          key={e.key}
                          entry={e}
                          open={openKey === e.key}
                          onToggle={() => setOpenKey(openKey === e.key ? null : e.key)}
                          gate={gate}
                          nowMs={nowMs}
                          tz={tz}
                        />
                      ))}
                    </ul>
                  ) : (
                    <p className="pl-quiet pl-quiet-top">
                      {view.roster.length === 0 ? 'No players seen this week.' : 'No player matches these filters.'}
                    </p>
                  )}
                  <p className="pl-foot">{view.rosterFoot(shown.length, view.roster.length)}</p>
                </Panel>
              ) : (
                <Panel flush level={2} title="Joins and leaves today" note={view.events.since ? `since ${view.events.since}` : undefined}>
                  <JoinsLeaves rows={view.events.rows} since={view.events.since} total={view.events.total} />
                </Panel>
              )}
            </div>
          </div>

          <p className="pl-note">{FOOTER_NOTE}</p>
        </>
      ) : null}
    </div>
  );
}
