import { useMemo, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { navigate } from 'wouter/use-browser-location';
import { getJson } from '../../api/client';
import { KEYS, afterAccountWrite } from '../../api/keys';
import type { WireAuditLog } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { copyText } from '../../lib/copyText';
import { Chip } from '../../kit/Chip';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { EmptyState, LoadingState } from '../../kit/States';
import { useToast } from '../../kit/Toast';
import { createAccount, deleteAccount, fetchAccounts, resetAccountPassword, updateAccount } from './accountsApi';
import {
  ADD_HELP,
  LEGEND,
  OWNER_ONLY,
  OWN_ROW,
  ROLE_CHOICES,
  ROLE_LABEL,
  accountFacts,
  accountsGate,
  accountsHeadline,
  actionError,
  askConfirm,
  cancelConfirm,
  confirmFor,
  createAccountPayload,
  createError,
  deletePayload,
  extraToast,
  extrasFor,
  lastSignIn,
  needsConfirm,
  newNameProblem,
  outcomeOf,
  parseAccounts,
  resetPayload,
  resetTwoStepOffer,
  rowActions,
  tempLine,
  toggleRow,
  twoStepCell,
  updateAccountPayload,
  type AccountRow,
  type ActionId,
  type ExtraKey,
  type OpenState,
  type Role,
  type Temp,
} from './accountsView';
import {
  AUDIT_FOOT,
  BANDS,
  NO_ENTRIES,
  NO_MATCH,
  VIEWER_STATE,
  auditCsv,
  auditGate,
  auditWhen,
  bandCounts,
  csvFileName,
  describeAuditEvent,
  exportToast,
  filterAudit,
  isBlocked,
  parseAuditRows,
  retentionLine,
  type AuditBand,
} from './auditView';
import { fullLabel, isoDay } from './whenLabels';
import './account.css';
import './accounts.css';

function Chevron() {
  return (
    <svg className="ax-chev" aria-hidden="true" width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="var(--mute)" strokeWidth="2" strokeLinecap="square">
      <path d="M6 3l5 5-5 5" />
    </svg>
  );
}

// ---------- Accounts ----------

function Gated({ title, detail }: { title: string; detail: string }) {
  return (
    <section className="k-panel">
      <EmptyState title={title}>{detail}</EmptyState>
    </section>
  );
}

function TempPassword({ temp, onDone }: { temp: Temp; onDone: () => void }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="ax-temp" role="status">
      <p className="ax-temp-line">{tempLine(temp.name)}</p>
      <code className="ax-temp-pw">{temp.password}</code>
      <Button
        kind="ghost"
        small
        onClick={() => {
          void copyText(temp.password).then((outcome) => {
            if (outcome === 'copied') {
              setCopied(true);
              window.setTimeout(() => setCopied(false), 1600);
            }
          });
        }}
      >
        {copied ? 'Copied' : 'Copy'}
      </Button>
      <Button kind="ghost" small onClick={onDone}>
        Done
      </Button>
    </div>
  );
}

function AddForm({ rows, busy, onCreate, onCancel }: { rows: AccountRow[]; busy: boolean; onCreate: (name: string, role: Role) => Promise<string>; onCancel: () => void }) {
  const [name, setName] = useState('');
  const [role, setRole] = useState<Role>('viewer');
  const [problem, setProblem] = useState('');
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const bad = newNameProblem(name, rows);
    setProblem(bad);
    if (bad || busy) return;
    setProblem(await onCreate(name, role));
  };
  return (
    <section className="k-panel" aria-labelledby="ax-add-h">
      <form className="ax-new" onSubmit={submit}>
        <h3 id="ax-add-h" className="ac-h">
          New account
        </h3>
        <div className="ax-new-grid">
          <label className="ac-label">
            Username
            <input className="ac-input" type="text" value={name} autoComplete="off" spellCheck={false} placeholder="for example, devops" onChange={(e) => setName(e.target.value)} />
          </label>
          <label className="ac-label">
            Role
            <select className="ac-select" value={role} onChange={(e) => setRole(e.target.value as Role)}>
              {ROLE_CHOICES.map((r) => (
                <option key={r.value} value={r.value}>
                  {r.label}
                </option>
              ))}
            </select>
          </label>
          <div className="ax-new-btns">
            <Button type="submit" small disabled={busy}>
              Create it
            </Button>
            <Button kind="ghost" small onClick={onCancel}>
              Cancel
            </Button>
          </div>
        </div>
        {problem && (
          <p className="ac-err" role="alert">
            {problem}
          </p>
        )}
        <p className="ax-help">{ADD_HELP}</p>
      </form>
    </section>
  );
}

type RowProps = {
  row: AccountRow;
  state: OpenState;
  busy: boolean;
  error: string;
  now: Date;
  zone: string | undefined;
  onToggle: () => void;
  onAsk: (kind: 'reset' | 'disable' | 'delete') => void;
  onCancel: () => void;
  onRun: (id: ActionId, clearTwoStep?: boolean) => void;
  onTick: (key: ExtraKey, on: boolean) => void;
};

function AccountItem({ row, state, busy, error, now, zone, onToggle, onAsk, onCancel, onRun, onTick }: RowProps) {
  const open = state.open === row.id;
  const step = twoStepCell(row);
  const asking = open && state.confirm?.id === row.id ? state.confirm.kind : null;
  const confirm = asking ? confirmFor(asking, row.name) : null;
  const offer = asking ? resetTwoStepOffer(asking, row) : null;
  const [clearTwoStep, setClearTwoStep] = useState(false);
  const extras = extrasFor(row);
  const actions = rowActions(row);
  const panelId = `ax-open-${row.id}`;
  return (
    <li className="ax-item">
      <button type="button" className="ax-row" aria-expanded={open} aria-controls={panelId} onClick={onToggle}>
        <span className="ax-name">
          {row.name} {row.isYou && <span className="ax-you">you</span>}
        </span>
        <span className="ax-role">{ROLE_LABEL[row.role]}</span>
        <span className={`ax-step${step.tone === 'needs' ? ' ax-step-needs' : step.tone === 'serious' ? ' ax-step-serious' : ''}`}>{step.text}</span>
        <span className="ax-last">{lastSignIn(row, now, zone)}</span>
        <Chevron />
      </button>
      {open && (
        <div id={panelId} className="ax-open">
          <dl className="ax-facts">
            {accountFacts(row, zone).map((f) => (
              <div key={f.k} className="ax-fact">
                <dt>{f.k}</dt>
                <dd>{f.v}</dd>
              </div>
            ))}
          </dl>
          {extras.length > 0 && (
            <fieldset className="ax-extras">
              <legend>Extras for this admin</legend>
              <div className="ax-ticks">
                {extras.map((x) => (
                  <label key={x.key} className="ax-tick">
                    <input type="checkbox" checked={x.on} disabled={busy} onChange={(e) => onTick(x.key, e.target.checked)} />
                    {x.label}
                  </label>
                ))}
              </div>
            </fieldset>
          )}
          {row.isYou && (
            <p className="ax-own">
              {OWN_ROW}{' '}
              <button type="button" className="ac-quiet" onClick={() => navigate(hrefFor('settings', { panel: 'security' }))}>
                Security
              </button>
              .
            </p>
          )}
          {error && (
            <p className="ax-row-err" role="alert">
              {error}
            </p>
          )}
          {actions.length > 0 && !confirm && (
            <div className="ax-acts">
              {actions.map((a) => (
                <Button key={a.id} kind={a.tone === 'redline' ? 'danger' : 'ghost'} small disabled={busy} onClick={() => (needsConfirm(a.id) ? onAsk(a.id) : onRun(a.id))}>
                  {a.label}
                </Button>
              ))}
            </div>
          )}
          {confirm && asking && (
            <div role="group" aria-label={confirm.text} className={`ax-confirm${confirm.tone === 'serious' ? ' ax-confirm-serious' : ''}`}>
              <span>{confirm.text}</span>
              {offer && (
                <label className="ax-tick ax-confirm-opt">
                  <input type="checkbox" checked={clearTwoStep} disabled={busy} onChange={(e) => setClearTwoStep(e.target.checked)} />
                  <span>
                    {offer.label}
                    <span className="ax-confirm-note">{offer.note}</span>
                  </span>
                </label>
              )}
              <Button
                kind="ghost"
                small
                onClick={() => {
                  setClearTwoStep(false);
                  onCancel();
                }}
              >
                Cancel
              </Button>
              <Button kind={asking === 'delete' ? 'danger' : 'primary'} small disabled={busy} onClick={() => {
                  onRun(asking, offer !== null && clearTwoStep);
                  setClearTwoStep(false);
                }}
              >
                {confirm.yes}
              </Button>
            </div>
          )}
        </div>
      )}
    </li>
  );
}

function OwnerAccounts() {
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const q = useQuery({ queryKey: KEYS.accounts, queryFn: fetchAccounts, retry: false });
  const rows = useMemo(() => parseAccounts(q.data), [q.data]);
  const now = useMemo(() => new Date(), [q.dataUpdatedAt]);
  const zone = session?.ui_timezone || undefined;
  const [state, setState] = useState<OpenState>({ open: null, confirm: null });
  const [adding, setAdding] = useState(false);
  const [busy, setBusy] = useState(false);
  const [temp, setTemp] = useState<Temp | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});

  /** Runs one write. The reply is read once; a temporary password goes to component state only, never to the query cache. */
  async function write(kind: ActionId | 'create' | 'update', name: string, role: Role, call: () => Promise<unknown>): Promise<unknown> {
    setBusy(true);
    try {
      const reply = await call();
      const out = outcomeOf(kind, name, role, reply);
      if (out.temp) setTemp(out.temp);
      if (out.toast) toast.show({ id: 'accounts', text: out.toast });
      await afterAccountWrite(qc);
      return reply;
    } finally {
      setBusy(false);
    }
  }

  const fail = (id: string, err: unknown) => setErrors((e) => ({ ...e, [id]: actionError(err) }));
  const clear = (id: string) => setErrors((e) => ({ ...e, [id]: '' }));

  async function runAction(row: AccountRow, id: ActionId, clearTwoStep = false) {
    clear(row.id);
    setState((s) => cancelConfirm(s));
    const call = () =>
      id === 'reset' ? resetAccountPassword(resetPayload(row.id, clearTwoStep)) : id === 'delete' ? deleteAccount(deletePayload(row.id)) : updateAccount(updateAccountPayload(row.id, { disabled: id === 'disable' }));
    try {
      await write(id, row.name, row.role, call);
      if (id === 'delete') setState({ open: null, confirm: null });
    } catch (err) {
      fail(row.id, err);
    }
  }

  async function tick(row: AccountRow, key: ExtraKey, on: boolean) {
    clear(row.id);
    try {
      await write('update', row.name, row.role, () => updateAccount(updateAccountPayload(row.id, { [key]: on })));
      toast.show({ id: 'accounts', text: extraToast(row, key, on) });
    } catch (err) {
      fail(row.id, err);
    }
  }

  /** Answers the problem sentence for the form, or an empty string when the account was made. */
  async function create(name: string, role: Role): Promise<string> {
    try {
      await write('create', name.trim(), role, () => createAccount(createAccountPayload(name, role)));
      setAdding(false);
      return '';
    } catch (err) {
      return createError(err, name);
    }
  }

  if (q.isPending) return <LoadingState what="accounts" />;
  if (q.isError) return <ErrorPanel what="Accounts" asked="the account list" error={q.error} onRetry={() => void q.refetch()} />;

  return (
    <div className="ax-stack">
      <div className="ax-top">
        <p className="ax-headline">{accountsHeadline(rows)}</p>
        {!adding && (
          <Button kind="ghost" small onClick={() => setAdding(true)}>
            Add an account
          </Button>
        )}
      </div>
      {temp && <TempPassword temp={temp} onDone={() => setTemp(null)} />}
      {adding && <AddForm rows={rows} busy={busy} onCreate={create} onCancel={() => setAdding(false)} />}
      <section className="k-panel" aria-label="Accounts">
        <div className="ax-head" aria-hidden="true">
          <span>Name</span>
          <span>Role</span>
          <span>Two-step</span>
          <span>Last sign-in</span>
          <span />
        </div>
        <ul className="ax-list">
          {rows.map((r) => (
            <AccountItem
              key={r.id}
              row={r}
              state={state}
              busy={busy}
              error={errors[r.id] ?? ''}
              now={now}
              zone={zone}
              onToggle={() => setState((s) => toggleRow(s, r.id))}
              onAsk={(kind) => setState((s) => askConfirm(s, r.id, kind))}
              onCancel={() => setState((s) => cancelConfirm(s))}
              onRun={(id, clearTwoStep) => void runAction(r, id, clearTwoStep)}
              onTick={(key, on) => void tick(r, key, on)}
            />
          ))}
        </ul>
      </section>
      <ul className="ax-legend">
        {LEGEND.map((l) => (
          <li key={l.role}>
            <strong>{l.role}</strong>: {l.text}
          </li>
        ))}
      </ul>
    </div>
  );
}

export function AccountsPanel() {
  const { session } = useSession();
  const gate = accountsGate(session);
  if (gate.kind === 'wait') return <LoadingState what="accounts" />;
  if (gate.kind === 'owner_only') return <Gated title={OWNER_ONLY.title} detail={OWNER_ONLY.detail} />;
  return <OwnerAccounts />;
}

// ---------- Audit log ----------

function AuditEntries({ doc }: { doc: ReturnType<typeof parseAuditRows> }) {
  const { session } = useSession();
  const toast = useToast();
  const zone = session?.ui_timezone || undefined;
  const now = useMemo(() => new Date(), []);
  const [band, setBand] = useState<AuditBand>('all');
  const [query, setQuery] = useState('');
  const counts = useMemo(() => bandCounts(doc.rows), [doc.rows]);
  const shown = useMemo(() => filterAudit(doc.rows, band, query), [doc.rows, band, query]);
  const note = retentionLine(doc.maxEntries, doc.retentionDays, doc.truncated);

  function exportCsv() {
    const file = csvFileName(isoDay(new Date(), zone));
    const url = URL.createObjectURL(new Blob([auditCsv(shown)], { type: 'text/csv;charset=utf-8' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = file;
    link.click();
    URL.revokeObjectURL(url);
    toast.show({ id: 'audit-csv', text: exportToast(shown.length, file) });
  }

  return (
    <div className="ax-stack">
      <div className="ax-tools">
        <div role="group" aria-label="Show" className="ax-chips">
          {BANDS.map((b) => (
            <Chip key={b.id} variant="choice" selected={band === b.id} onClick={() => setBand(b.id)}>
              {b.label}
              <span className="ax-chip-n">{counts[b.id]}</span>
            </Chip>
          ))}
        </div>
        <label className="ax-search">
          Search the audit log
          <input className="ac-input" type="search" value={query} placeholder="Who or what" onChange={(e) => setQuery(e.target.value)} />
        </label>
        <Button kind="ghost" small onClick={exportCsv}>
          Export CSV
        </Button>
      </div>
      <section className="k-panel" aria-label="Audit entries">
        <ul className="ax-entries">
          {shown.map((r) => (
            <li key={r.id} className="ax-entry">
              <span className="ax-when" title={fullLabel(r.at, zone)}>
                {auditWhen(r, now, zone)}
              </span>
              <span className="ax-actor">{r.actor}</span>
              <span className="ax-what">
                {describeAuditEvent(r)} <span className="ax-event">{r.event}</span>
              </span>
              <span>{isBlocked(r) && <span className="k-tag k-tag-serious">Blocked</span>}</span>
            </li>
          ))}
        </ul>
        {shown.length === 0 && <p className="ax-none">{doc.rows.length === 0 ? NO_ENTRIES : NO_MATCH}</p>}
      </section>
      {note && <p className="ax-foot">{note}</p>}
      <p className="ax-foot">{AUDIT_FOOT}</p>
    </div>
  );
}

function ReadAudit() {
  const q = useQuery({ queryKey: KEYS.auditLog, queryFn: () => getJson<WireAuditLog>('/api/audit-log'), retry: false });
  const doc = useMemo(() => parseAuditRows(q.data), [q.data]);
  if (q.isPending) return <LoadingState what="the audit log" />;
  if (q.isError) return <ErrorPanel what="The audit log" asked="the entries" error={q.error} onRetry={() => void q.refetch()} />;
  return <AuditEntries doc={doc} />;
}

/** Admins and owners read the log. A viewer is shown a calm state and no request is made (Java refuses with read_only_account). */
export function AuditPanel() {
  const { session } = useSession();
  const gate = auditGate(session);
  if (gate === 'wait') return <LoadingState what="the audit log" />;
  if (gate === 'refused') return <Gated title={VIEWER_STATE.title} detail={VIEWER_STATE.detail} />;
  return <ReadAudit />;
}

export default AccountsPanel;
