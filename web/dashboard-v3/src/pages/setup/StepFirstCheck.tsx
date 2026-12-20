import { useEffect, useRef, type Dispatch } from 'react';
import { ApiError, getJson, postJson } from '../../api/client';
import type { WireOnboardingDiscoveryStatus } from '../../api/wire.gen';
import { Button } from '../../kit/Button';
import { BUTTONS, CHECK, checkDone } from './setupCopy';
import { DISCOVERY_POLL_MS, DISCOVERY_STAGES, type DiscoveryEvent, type DiscoveryState } from './setupView';
import { Tick, Warn } from './SetupRail';
import { checkFailHead } from './wizardState';

type Props = { state: DiscoveryState; dispatch: Dispatch<DiscoveryEvent> };

const fmt = (n: number): string => n.toLocaleString('en-US');

/** Step 5. Starts the check (409 joins one that is already running) and polls its status every 400 ms until the reducer says done or failed. */
export default function StepFirstCheck({ state, dispatch }: Props) {
  const phase = state.phase;
  const polling = useRef(false);

  useEffect(() => {
    if (phase !== 'starting') return;
    let live = true;
    postJson('/api/onboarding/discovery/start').then(
      () => live && dispatch({ type: 'start-reply', status: 202, now: Date.now() }),
      (e: unknown) => live && dispatch({ type: 'start-reply', status: e instanceof ApiError ? e.status : 0, now: Date.now() }),
    );
    return () => {
      live = false;
    };
  }, [phase, dispatch]);

  useEffect(() => {
    if (phase !== 'running') return;
    const id = window.setInterval(() => {
      dispatch({ type: 'tick', now: Date.now() });
      if (polling.current) return;
      polling.current = true;
      getJson<WireOnboardingDiscoveryStatus>('/api/onboarding/discovery/status')
        .then((reply) => dispatch({ type: 'poll', reply, now: Date.now() }))
        .catch(() => dispatch({ type: 'poll-failed', now: Date.now() }))
        .finally(() => {
          polling.current = false;
        });
    }, DISCOVERY_POLL_MS);
    return () => window.clearInterval(id);
  }, [phase, dispatch]);

  const counts = state.phase === 'done' ? state.counts : null;
  const values = counts ? [counts.logs, counts.crashes, counts.jars, counts.issues].map(fmt) : [CHECK.pending, CHECK.pending, CHECK.pending, CHECK.pending];
  const at = state.phase === 'running' ? state.stageIndex : state.phase === 'failed' ? (state.stageIndex ?? 0) : state.phase === 'done' ? DISCOVERY_STAGES.length : -1;
  const modrinth = state.phase === 'running' || state.phase === 'done' ? state.modrinth : undefined;
  const showStages = state.phase !== 'idle';
  const width = state.phase === 'done' ? 100 : at < 0 ? 0 : Math.round(((at + 0.5) / DISCOVERY_STAGES.length) * 100);
  return (
    <div className="su-stack su-enter">
      <ul className="su-tiles" aria-label="What the first check found">
        {CHECK.tiles.map((label, i) => (
          <li key={label} className="su-tile">
            <span className="su-tile-k">{label}</span>
            <span className="su-tile-v" data-pending={!counts} data-look={counts && i === 3 && counts.issues > 0}>
              {values[i]}
            </span>
          </li>
        ))}
      </ul>
      {state.phase === 'idle' || state.phase === 'failed' ? (
        <div>
          <Button className="su-run" onClick={() => dispatch({ type: 'start' })}>
            {state.phase === 'failed' ? BUTTONS.retry : CHECK.run}
          </Button>
        </div>
      ) : null}
      {showStages ? (
        <div className="su-box-panel">
          <div className="su-bar" aria-hidden="true">
            <span style={{ width: `${width}%` }} />
          </div>
          <ol className="su-stages" aria-label={CHECK.stagesLabel}>
            {DISCOVERY_STAGES.map((s, i) => {
              const mark = i < at ? 'done' : i === at ? (state.phase === 'failed' ? 'fail' : 'now') : 'wait';
              return (
                <li key={s.id} className="su-stage" data-mark={mark}>
                  <span className="su-stage-mark" aria-hidden="true">
                    {mark === 'done' ? <Tick size={12} /> : mark === 'fail' ? '!' : mark === 'now' ? '●' : ''}
                  </span>
                  <span>{s.label}</span>
                  <span className="sr-only">{mark === 'done' ? ', done' : mark === 'now' ? ', working on it' : mark === 'fail' ? ', stopped here' : ', waiting'}</span>
                </li>
              );
            })}
            {modrinth ? (
              <li className="su-stage" data-mark={modrinth === 'done' ? 'done' : 'now'}>
                <span className="su-stage-mark" aria-hidden="true">{modrinth === 'done' ? <Tick size={12} /> : '●'}</span>
                <span>{CHECK.modrinth}</span>
                <span className="sr-only">{modrinth === 'done' ? ', done' : ', working on it'}</span>
              </li>
            ) : null}
          </ol>
        </div>
      ) : null}
      <div aria-live="polite">
        {state.phase === 'done' ? (
          <p className="su-msg" data-tone="ink">
            <Tick size={16} />
            <span>
              <b>{CHECK.doneHead}</b> {checkDone(state.counts.issues)}
            </span>
          </p>
        ) : null}
        {state.phase === 'failed' ? (
          <p className="su-msg" data-tone="warn">
            <Warn />
            <span>
              <b>{checkFailHead(state.stageIndex)}</b> {state.message === CHECK.failBody ? '' : `${state.message} `}{CHECK.failBody}
            </span>
          </p>
        ) : null}
      </div>
    </div>
  );
}
