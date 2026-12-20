import { useId, useRef, useState } from 'react';
import { Button } from '../../kit/Button';
import { HOST_AUTO, HOST_COPY, hostOptionGroups, type HostChoice } from '../settings/hostChoice';
import type { hostRowView } from './setupView';

type Props = {
  row: ReturnType<typeof hostRowView>;
  /** The saved choice: auto or an id. */
  current: string;
  choices: readonly HostChoice[];
  canChange: boolean;
  /** Saves the pick. Resolves to an error sentence, or an empty string when it saved. */
  onSave: (choice: string) => Promise<string>;
};

/** The "Where it runs" row on Welcome: the name and how it is known, with a Change button that opens a native select. */
export default function HostRow({ row, current, choices, canChange, onSave }: Props) {
  const [open, setOpen] = useState(false);
  const [value, setValue] = useState(HOST_AUTO);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const select = useRef<HTMLSelectElement>(null);
  const uid = useId();
  const { auto, groups } = hostOptionGroups(choices);

  const show = () => {
    setValue(current || HOST_AUTO);
    setError('');
    setOpen(true);
    queueMicrotask(() => select.current?.focus());
  };
  const close = () => {
    setOpen(false);
    queueMicrotask(() => document.getElementById(`${uid}-c`)?.focus());
  };
  const save = async () => {
    setBusy(true);
    setError('');
    const said = await onSave(value);
    setBusy(false);
    if (said) setError(said);
    else close();
  };

  return (
    <div className="su-host">
      <div className="su-host-line">
        <span className="su-host-k" id={`${uid}-k`}>{row.k}</span>
        <span className="su-host-v">
          {row.v}
          {row.how ? <span className="su-host-how">{row.how}</span> : null}
        </span>
        {canChange && choices.length > 0 && !open ? (
          <Button id={`${uid}-c`} kind="ghost" small aria-label={`${HOST_COPY.change} ${row.k.toLowerCase()}`} onClick={show}>
            {HOST_COPY.change}
          </Button>
        ) : null}
      </div>
      {open ? (
        <div className="su-host-edit">
          <label htmlFor={`${uid}-s`} className="su-host-label">{row.k}</label>
          <select
            id={`${uid}-s`}
            ref={select}
            className="st-select"
            value={value}
            disabled={busy}
            aria-describedby={error ? `${uid}-e` : undefined}
            aria-invalid={error ? true : undefined}
            onChange={(e) => setValue(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Escape' && !busy) close();
            }}
          >
            <option value={auto.value}>{auto.label}</option>
            {groups.map((g) => (
              <optgroup key={g.label} label={g.label}>
                {g.options.map((o) => (
                  <option key={o.value} value={o.value}>{o.label}</option>
                ))}
              </optgroup>
            ))}
          </select>
          <Button small disabled={busy} onClick={() => void save()}>{busy ? HOST_COPY.saving : HOST_COPY.save}</Button>
          <Button kind="ghost" small disabled={busy} onClick={close}>{HOST_COPY.cancel}</Button>
          {error ? <p id={`${uid}-e`} role="alert" className="st-err su-host-err">{error}</p> : null}
        </div>
      ) : null}
    </div>
  );
}
