import { Link } from 'wouter';
import { hrefFor } from '../../app/pages';
import { SwitchButton } from './EngineParts';
import { fieldDisabled } from './settingsView';
import { fieldAccess, fieldHelp, groupNote, hostPanelLine, panelsFor, type Edits, type NoteCtx } from './pageModel';
import { hostOptionGroups } from './hostChoice';
import type { FieldSpec, FormPanel, SettingsForm } from './types';
import './engine.css';
import './settings.css';

export type FormCtx = {
  /** The form with edits laid over it. */
  form: SettingsForm;
  base: SettingsForm;
  edits: Edits;
  errors: Record<string, string>;
  role?: string;
  canWrite: boolean;
  onEdit: (key: string, value: string | boolean) => void;
};

const same = (f: FieldSpec, ctx: FormCtx): boolean => !(f.key in ctx.edits) || String(ctx.form[f.key]) === String(ctx.base[f.key]);

/** One control: a switch, a number box with its unit, or a select. Read only values are drawn by the row. */
export function Control({ f, ctx, labelId, helpId }: { f: FieldSpec; ctx: FormCtx; labelId: string; helpId: string }) {
  const { disabled: locked, title } = fieldAccess(f, ctx.role, ctx.canWrite);
  const disabled = locked || fieldDisabled(f, ctx.form);
  const value = ctx.form[f.key];
  const id = `f-${f.key}`;
  const changed = !same(f, ctx);
  if (f.kind === 'switch') {
    return <SwitchButton id={id} on={value === true} disabled={disabled} labelledBy={labelId} title={title} onClick={() => ctx.onEdit(f.key, value !== true)} />;
  }
  if (f.kind === 'select' && f.key === 'host_choice') {
    const { auto, groups } = hostOptionGroups(Array.isArray(ctx.form.host_choices) ? (ctx.form.host_choices as never) : []);
    return (
      <select id={id} className="st-select" data-changed={changed} value={String(value)} disabled={disabled} title={title || undefined} aria-describedby={helpId} onChange={(e) => ctx.onEdit(f.key, e.target.value)}>
        <option value={auto.value}>{auto.label}</option>
        {groups.map((g) => (
          <optgroup key={g.label} label={g.label}>
            {g.options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </optgroup>
        ))}
      </select>
    );
  }
  if (f.kind === 'select') {
    return (
      <select id={id} className="st-select" data-changed={changed} value={String(value)} disabled={disabled} title={title || undefined} aria-describedby={helpId} onChange={(e) => ctx.onEdit(f.key, e.target.value)}>
        {(f.options ?? []).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
      </select>
    );
  }
  const error = ctx.errors[f.key];
  const text = f.key in ctx.edits ? String(ctx.edits[f.key]) : String(value);
  return (
    <span className="st-num">
      <input
        id={id}
        className="st-input"
        type="number"
        inputMode="decimal"
        step="any"
        data-changed={changed}
        value={text}
        disabled={disabled}
        title={title || undefined}
        aria-invalid={error ? 'true' : 'false'}
        aria-describedby={helpId}
        onChange={(e) => ctx.onEdit(f.key, e.target.value)}
      />
      <span className="st-unit">{f.unit}</span>
    </span>
  );
}

/** A read only value from the server's own config. The backup folder links to the Backups page. */
function ReadOnly({ f, ctx }: { f: FieldSpec; ctx: FormCtx }) {
  const raw = String(ctx.form[f.key] ?? '').trim();
  const shown = f.key === 'backup_dirs' && !raw ? 'None' : f.unit ? `${raw} ${f.unit}` : raw;
  const mono = f.key !== 'lookback_hours' && f.key !== 'backup_dirs';
  return (
    <span className="st-text">
      <span className={mono ? 'st-text-mono' : undefined}>{shown}</span>
      {f.key === 'backup_dir' ? <Link href={hrefFor('backups')} className="st-link">Open Backups</Link> : null}
    </span>
  );
}

type Props = { panel: FormPanel; ctx: FormCtx; notes: Omit<NoteCtx, 'now' | 'zone'> & { now: Date; zone?: string }; hostPanel?: { panel: unknown; name: unknown } };

/** One form section: the board's panels in order, every row a label, help, optional red error and its control. */
export default function FieldForm({ panel, ctx, notes, hostPanel }: Props) {
  return (
    <div className="st-stack">
      {panelsFor(panel).map((p) => {
        const note = groupNote(p.title, notes);
        const slug = p.title.toLowerCase().replace(/[^a-z0-9]+/g, '-');
        return (
          <section key={p.title} className="st-panel" aria-labelledby={`p-${slug}`}>
            <div className="st-panel-head">
              <h3 id={`p-${slug}`}>{p.title}</h3>
              {note ? <p className="st-panel-note">{note}</p> : null}
              {p.title === 'Modrinth' && panel === 'integrations' ? (
                <p className="st-panel-note">
                  {notes.modrinthOn ? 'Modrinth lookup is on. Change it in ' : 'Modrinth lookup is off. Turn it on in '}
                  <Link href={hrefFor('settings', { panel: 'internet' })} className="st-link">Internet use</Link>.
                </p>
              ) : null}
            </div>
            {p.fields.map((f) => {
              const id = `f-${f.key}`;
              const err = ctx.errors[f.key];
              return (
                <div key={f.key} className="st-row">
                  <div>
                    <label id={`${id}-l`} htmlFor={id} className="st-label">{f.label}</label>
                    <p id={`${id}-h`} className="st-help">{fieldHelp(f, ctx.form)}</p>
                    {err ? <p role="alert" className="st-err">{err}</p> : null}
                  </div>
                  <div className="st-ctl">
                    {f.kind === 'text' ? <ReadOnly f={f} ctx={ctx} /> : <Control f={f} ctx={ctx} labelId={`${id}-l`} helpId={`${id}-h`} />}
                  </div>
                </div>
              );
            })}
          </section>
        );
      })}
      {panel === 'backups' && hostPanel ? (
        <section className="st-panel" aria-labelledby="p-host">
          <div className="st-block">
            <h3 id="p-host">Backups made by a host panel</h3>
            <p>{hostPanelLine(hostPanel.panel, hostPanel.name)}</p>
            <Link href={hrefFor('backups')} className="st-link">Set it up on the Backups page</Link>
          </div>
        </section>
      ) : null}
    </div>
  );
}
