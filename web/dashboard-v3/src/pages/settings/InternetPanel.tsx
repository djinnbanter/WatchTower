import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireOutbound, WireSettings } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import { PanelHead, SwitchButton } from './EngineParts';
import { INTERNET_FOOT, INTERNET_INTRO, internetGoes, internetToast } from './engineView';
import { SETTINGS_LOADING_TIP, rulebookTurnOnPayload } from './rulebookView';
import { internetView, settingsWriteError } from './settingsView';
import './engine.css';

/** Settings, Internet use: one switch per call WatchTower can make. Owner only (OutboundRoutes.java:66, OutboundSettings.java:46-49). */
export default function InternetPanel() {
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const owner = session?.role === 'owner';
  const q = useQuery({ queryKey: KEYS.outbound, queryFn: () => getJson<WireOutbound>('/api/outbound'), enabled: owner, retry: false });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), enabled: owner, retry: false });
  const save = useMutation({
    mutationFn: (v: { key: string; label: string; on: boolean }) => postJson('/api/settings', rulebookTurnOnPayload({ [v.key]: v.on }, settingsQ.data)),
    onSuccess: (_d, v) => {
      toast.show({ id: `internet-${v.key}`, text: internetToast(v.label, v.on) });
      void qc.invalidateQueries({ queryKey: KEYS.outbound });
      void qc.invalidateQueries({ queryKey: KEYS.settings });
    },
    onError: (e, v) => toast.show({ id: `internet-${v.key}`, text: settingsWriteError(e) }),
  });

  /** The rulebook switch waits for settings: turning it on needs the saved source to pick the right one (P17). */
  const waitForSettings = (key: string) => key === 'RULEBOOK_UPDATES' && !settingsQ.data;
  const view = internetView(session?.role, q.data, q.error);
  if (view.kind === 'owner_only') return <EmptyState title="Internet use is for the owner">{view.text}</EmptyState>;
  if (view.kind === 'loading') return <LoadingState what="Internet use" />;
  if (view.kind === 'failed') return <ErrorState error={q.error} action={<Button kind="ghost" small onClick={() => void q.refetch()}>Try again</Button>} />;

  return (
    <div className="en-stack">
      <section className="en-panel" aria-labelledby="in-h">
        <PanelHead id="in-h" title="Internet use">
          <Tag>{view.summary}</Tag>
        </PanelHead>
        <p className="en-p en-p-lead">{INTERNET_INTRO}</p>
        <ul className="en-list en-list-flush">
          {view.rows.map((r) => {
            const id = `in-${r.key}`;
            return (
              <li key={r.key} className="en-row">
                <span className="en-row-main">
                  <span id={id} className="en-row-name">
                    {r.label}
                  </span>
                  <span className="en-row-help">
                    Sends: {r.sends || 'Not listed.'} {internetGoes(r.hostText, r.alsoFor)} <span className="en-key">{r.key}</span>
                  </span>
                </span>
                <SwitchButton on={r.on} disabled={save.isPending || waitForSettings(r.key)} labelledBy={id} title={waitForSettings(r.key) ? SETTINGS_LOADING_TIP : undefined} onClick={() => save.mutate({ key: r.key, label: r.label, on: !r.on })} />
              </li>
            );
          })}
        </ul>
      </section>
      <p className="en-foot">{INTERNET_FOOT}</p>
    </div>
  );
}
