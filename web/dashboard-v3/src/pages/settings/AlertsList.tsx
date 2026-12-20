import { useId, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireRulebookRules, WireSettings } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ErrorState, LoadingState } from '../../kit/States';
import { useToast } from '../../kit/Toast';
import { VIEW_ONLY_TITLE } from '../mods/view';
import { ALERTS_INTRO, CHECKS_AREA, NO_ALERT_MATCH, alertChecks, alertToast, alertsCount, alertsView, areaState } from './alertsView';
import { SwitchButton } from './EngineParts';
import { RULE_LOCKED_TIP, UNDONE, checkBody, checkToast, ruleSwitchBody } from './engineView';
import { settingsWriteError } from './settingsView';
import './engine.css';
import './alerts.css';

const Chevron = () => (
  <svg className="al-chev" aria-hidden="true" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
    <path d="M6 3l5 5-5 5" />
  </svg>
);

/** Settings > Alerts: every issue rule by area with its switch, then the six checks. Switches use the rule switch route and the checks settings route. */
export function AlertsList() {
  const qc = useQueryClient();
  const toast = useToast();
  const { session } = useSession();
  const canWrite = Boolean(session?.can_write);
  const headId = useId();
  const searchId = useId();
  const [query, setQuery] = useState('');
  const [onlyOff, setOnlyOff] = useState(false);
  const rulesQ = useQuery({ queryKey: KEYS.rulebookRules, queryFn: () => getJson<WireRulebookRules>('/api/rulebook/rules'), retry: false });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), retry: false });
  const view = useMemo(() => alertsView(rulesQ.data, query, onlyOff), [rulesQ.data, query, onlyOff]);
  const checks = useMemo(() => alertChecks(settingsQ.data?.checks, query, onlyOff), [settingsQ.data, query, onlyOff]);

  const refresh = () => {
    void qc.invalidateQueries({ queryKey: KEYS.rulebookRules });
    void qc.invalidateQueries({ queryKey: KEYS.rulebook });
    void qc.invalidateQueries({ queryKey: KEYS.settings });
  };
  const flipRule = useMutation({
    mutationFn: (v: { id: string; on: boolean }) => postJson('/api/rulebook/rules/switch', ruleSwitchBody(v.id, v.on)),
    onSuccess: refresh,
    onError: (e, v) => toast.show({ id: `alert-${v.id}`, text: settingsWriteError(e) }),
  });
  const flipCheck = useMutation({
    mutationFn: (v: { key: string; on: boolean }) => postJson('/api/settings', checkBody(v.key, v.on)),
    onSuccess: refresh,
    onError: (e, v) => toast.show({ id: `check-${v.key}`, text: settingsWriteError(e) }),
  });
  const busy = flipRule.isPending || flipCheck.isPending;

  function toggleRule(id: string, title: string, on: boolean) {
    flipRule.mutate(
      { id, on },
      {
        onSuccess: () =>
          toast.show({
            id: `alert-${id}`,
            text: alertToast(title, on),
            undo: () => flipRule.mutate({ id, on: !on }, { onSuccess: () => toast.show({ id: `alert-${id}`, text: UNDONE }) }),
          }),
      },
    );
  }
  function toggleCheck(key: string, name: string, on: boolean) {
    flipCheck.mutate(
      { key, on },
      {
        onSuccess: () =>
          toast.show({
            id: `check-${key}`,
            text: checkToast(name, on),
            undo: () => flipCheck.mutate({ key, on: !on }, { onSuccess: () => toast.show({ id: `check-${key}`, text: UNDONE }) }),
          }),
      },
    );
  }

  if (rulesQ.isPending) return <LoadingState what="alerts" />;
  if (!rulesQ.data) return <ErrorState error={rulesQ.error} action={<Button kind="ghost" small onClick={() => void rulesQ.refetch()}>Try again</Button>} />;

  const filtering = query.trim() !== '' || onlyOff;
  const total = view.total + checks.total;
  const shown = view.shown + checks.rows.length;
  const noneShown = shown === 0;
  // Folds are closed until someone searches or filters; the key re-mounts them so the open state follows the filter.
  const mode = filtering ? 'open' : 'shut';

  return (
    <section className="en-panel al-panel" aria-labelledby={headId}>
      <div className="en-head">
        <h3 id={headId} className="en-h">Every alert</h3>
        <span className="en-mono">{view.off + (checks.total - checks.onCount)} turned off</span>
      </div>
      <div className="al-body">
        <p className="en-p al-intro">{ALERTS_INTRO}</p>
        <div className="al-filters">
          <label className="en-field" htmlFor={searchId}>
            <span>Search alerts</span>
            <input id={searchId} type="search" className="en-input" value={query} placeholder="Search by name or area" onChange={(e) => setQuery(e.target.value)} />
          </label>
          <label className="al-check">
            <input type="checkbox" checked={onlyOff} onChange={(e) => setOnlyOff(e.target.checked)} />
            <span>Show only turned off</span>
          </label>
        </div>
        <p role="status" className="en-count al-count">{alertsCount(shown, total)}</p>
        {noneShown ? <p className="en-none">{NO_ALERT_MATCH}</p> : null}

        {checks.rows.length ? (
          <details className="al-area" key={`${CHECKS_AREA}-${mode}`} open={filtering || undefined}>
            <summary>
              <Chevron />
              <span className="al-area-name">{CHECKS_AREA}</span>
              <span className="en-mono">{areaState(checks.onCount, checks.total)}</span>
            </summary>
            <ul className="al-list">
              {checks.rows.map((c) => {
                const id = `chk-${c.key}`;
                return (
                  <li key={c.key} className="al-row">
                    <span className="al-main">
                      <span id={id} className="al-title">{c.name}</span>
                      {c.help ? <span className="al-note">{c.help}</span> : null}
                    </span>
                    <SwitchButton on={c.on} disabled={!canWrite || busy} labelledBy={id} title={canWrite ? '' : VIEW_ONLY_TITLE} onClick={() => toggleCheck(c.key, c.name, !c.on)} />
                  </li>
                );
              })}
            </ul>
          </details>
        ) : null}

        {view.areas.map((a) => (
          <details className="al-area" key={`${a.name}-${mode}`} open={filtering || undefined}>
            <summary>
              <Chevron />
              <span className="al-area-name">{a.name}</span>
              <span className="en-mono">{areaState(a.onCount, a.total)}</span>
            </summary>
            <ul className="al-list">
              {a.rows.map((r) => {
                const id = `al-${r.id.replace(/[^a-z0-9]/gi, '-')}`;
                return (
                  <li key={r.id} className="al-row">
                    <span className="al-main" title={r.id}>
                      <span id={id} className="al-title">{r.title}</span>
                      {r.note ? <span className="al-note al-note-warn">{r.note}</span> : null}
                    </span>
                    <SwitchButton
                      on={r.on}
                      disabled={r.locked || !canWrite || busy}
                      labelledBy={id}
                      title={r.locked ? RULE_LOCKED_TIP : canWrite ? '' : VIEW_ONLY_TITLE}
                      onClick={() => toggleRule(r.id, r.title, !r.on)}
                    />
                  </li>
                );
              })}
            </ul>
          </details>
        ))}
      </div>
    </section>
  );
}

export default AlertsList;
