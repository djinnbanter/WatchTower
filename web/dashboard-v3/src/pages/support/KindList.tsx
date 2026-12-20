import { useMemo } from 'react';
import type { CustomSettings } from './custom';
import { applyDraft, initialDraft, pickerFiles, toggleKey } from './picker';
import type { FileKind } from './picker';
import { packSize, stampText } from './view';
import type { BuiltCatalog } from './view';

/** The Custom card's tick list for one kind of file: only logs, or only crash reports, newest first. */
export function KindList({
  cat,
  kind,
  settings,
  zone,
  disabled,
  onChange,
}: {
  cat: BuiltCatalog;
  kind: FileKind;
  settings: CustomSettings;
  zone?: string;
  disabled: boolean;
  onChange: (next: CustomSettings) => void;
}) {
  const files = useMemo(() => pickerFiles(cat, kind), [cat, kind]);
  const picked = new Set(initialDraft(cat, settings).selected);
  if (files.length === 0) return <p className="sp-empty">{kind === 'log' ? 'No log files found on this server.' : 'No crash reports on disk.'}</p>;
  return (
    <ul className="sp-checks sp-kind-list" aria-label={kind === 'log' ? 'Logs' : 'Crash reports'}>
      {files.map((f) => (
        <li key={f.key}>
          <label className="sp-check">
            <input
              type="checkbox"
              checked={picked.has(f.key)}
              disabled={disabled}
              onChange={(e) => onChange(applyDraft(cat, settings, toggleKey(initialDraft(cat, settings), f.key, e.target.checked)))}
            />
            <span className="sp-check-body">
              <span className="sp-mono">{f.name}</span>
              <span className="sp-row-meta">
                {f.mtime > 0 ? stampText(f.mtime * 1000, zone) : ''}
                {f.size > 0 ? `${f.mtime > 0 ? ', ' : ''}${packSize(f.size)}` : ''}
              </span>
            </span>
          </label>
        </li>
      ))}
    </ul>
  );
}
