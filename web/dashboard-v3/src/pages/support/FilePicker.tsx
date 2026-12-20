import { useEffect, useId, useMemo, useState } from 'react';
import { Button } from '../../kit/Button';
import { Chip } from '../../kit/Chip';
import { Dialog } from '../../kit/Dialog';
import type { CustomSettings } from './custom';
import {
  ESTIMATE_NOTE, NO_FILTER, RANGE_CHIPS, TYPE_LABELS, applyDraft, pickerFiles, clearShown, countLine, crashAnchor, footerSize, initialDraft,
  selectShown, toggleKey, typeChoices, visibleFiles,
} from './picker';
import type { Draft, FileKind, Filter, RangeId, TypeFilter } from './picker';
import type { PresetId } from './types';
import { packSize, stampText } from './view';
import type { BuiltCatalog } from './view';

type Props = {
  open: boolean;
  /** Show only logs or only crash reports. Leave out for both. */
  kind?: FileKind;
  cat: BuiltCatalog;
  from: PresetId;
  settings: CustomSettings;
  zone?: string;
  /** Milliseconds, taken once when the page opened, so the date chips do not shift while the dialog is up. */
  now: number;
  onApply: (next: CustomSettings) => void;
  onClose: () => void;
};

/** One dialog for the pack's logs and crash reports. The draft is kept here and only reaches the page on "Use these files". */
export function FilePicker({ open, kind, cat, from, settings, zone, now, onApply, onClose }: Props) {
  const files = useMemo(() => pickerFiles(cat, kind), [cat, kind]);
  const allFiles = useMemo(() => pickerFiles(cat), [cat]);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [filter, setFilter] = useState<Filter>(NO_FILTER);
  const ids = { search: useId(), type: useId(), when: useId() };

  useEffect(() => {
    if (open) {
      setDraft(initialDraft(cat, settings));
      setFilter(NO_FILTER);
    } else {
      setDraft(null);
    }
    // The draft starts from the page's settings each time the dialog opens, and not again while it is open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const nowSec = Math.floor(now / 1000);
  const selected = draft?.selected ?? [];
  const shown = useMemo(() => visibleFiles(files, filter, nowSec, selected, allFiles), [files, filter, nowSec, selected, allFiles]);
  const anchor = useMemo(() => crashAnchor(allFiles, selected), [files, selected]);
  const picked = new Set(selected);
  const tickedLogs = files.filter((f) => f.kind === 'log' && picked.has(f.key)).length;
  const tickedCrashes = files.filter((f) => f.kind === 'crash' && picked.has(f.key)).length;
  const foot = draft ? footerSize(cat, from, settings, draft) : null;

  const patch = (p: Partial<Filter>) => setFilter((f) => ({ ...f, ...p }));

  const footer = draft ? (
    <div className="sp-pick-foot">
      <div className="sp-pick-size">
        {foot ? (
          <>
            <p className="sp-pick-size-line" data-over={foot.over}>
              <span>{foot.text}</span>
              <span className="sp-pick-size-fits">{foot.fits}</span>
            </p>
            <div className="sp-track sp-pick-track" role="img" aria-label={`${foot.text}. ${foot.fits}`}>
              <span className="sp-fill" data-over={foot.over} style={{ width: `${foot.pct}%` }} />
            </div>
            <p className="sp-pick-note">{ESTIMATE_NOTE}</p>
          </>
        ) : (
          <p className="sp-pick-size-line">WatchTower can’t tell the size before the pack is built.</p>
        )}
      </div>
      <div className="sp-pick-actions">
        <Button kind="ghost" onClick={onClose}>
          Cancel
        </Button>
        <Button
          onClick={() => {
            onApply(applyDraft(cat, settings, draft));
            onClose();
          }}
        >
          Use these files
        </Button>
      </div>
    </div>
  ) : null;

  return (
    <Dialog open={open} onClose={onClose} title={kind === 'crash' ? 'Choose crash reports for the pack' : kind === 'log' ? 'Choose logs for the pack' : 'Choose files for the pack'} subtitle={kind === 'crash' ? 'Newest first.' : 'Newest first. Logs go in whole.'} footer={footer}>
      {draft ? (
        <div className="sp-pick">
          <div className="sp-pick-controls">
            <label className="sp-pick-field sp-pick-search" htmlFor={ids.search}>
              <span>Search files</span>
              <input id={ids.search} type="search" className="sp-pick-input" value={filter.query} placeholder="Name or crash date" onChange={(e) => patch({ query: e.target.value })} />
            </label>
            <label className="sp-pick-field" htmlFor={ids.type}>
              <span>Type</span>
              <select id={ids.type} className="sp-pick-input" value={filter.type} onChange={(e) => patch({ type: e.target.value as TypeFilter })}>
                {typeChoices(files).map((t) => (
                  <option key={t.id} value={t.id}>
                    {t.label}
                  </option>
                ))}
              </select>
            </label>
          </div>

          <div className="sp-pick-when" role="group" aria-labelledby={ids.when}>
            <span id={ids.when} className="sp-pick-legend">
              Changed
            </span>
            {RANGE_CHIPS.map((r) => {
              const none = r.id === 'crash' && anchor === null;
              return (
                <Chip
                  key={r.id}
                  selected={filter.range === r.id}
                  disabled={none}
                  title={none ? 'There are no crash reports to centre on.' : r.id === 'crash' && anchor !== null ? `Files changed from 2 hours before to 24 hours after ${stampText(anchor * 1000, zone)}.` : undefined}
                  onClick={() => patch({ range: r.id as RangeId })}
                >
                  {r.label}
                </Chip>
              );
            })}
          </div>

          <div className="sp-pick-bar">
            <Button kind="ghost" small onClick={() => setDraft((d) => (d ? selectShown(d, shown) : d))} disabled={shown.length === 0}>
              Select all
            </Button>
            <Button kind="ghost" small onClick={() => setDraft((d) => (d ? clearShown(d, shown) : d))} disabled={shown.length === 0}>
              Select none
            </Button>
            <p className="sp-pick-count" role="status">
              {countLine(tickedLogs, tickedCrashes)}
            </p>
          </div>

          {files.length === 0 ? <p className="sp-empty">No log files or crash reports found on this server.</p> : null}
          {files.length > 0 && shown.length === 0 ? <p className="sp-empty">No file matches. Clear the search or pick another time range.</p> : null}
          <ul className="sp-pick-list" aria-label="Files">
            {shown.map((f) => (
              <li key={f.key}>
                <label className="sp-pick-row">
                  <input type="checkbox" checked={picked.has(f.key)} onChange={(e) => setDraft((d) => (d ? toggleKey(d, f.key, e.target.checked) : d))} />
                  <span className="sp-pick-body">
                    <span className="sp-mono">{f.name}</span>
                    <span className="sp-row-meta">
                      {TYPE_LABELS[f.type]}
                      {f.mtime > 0 ? `, ${stampText(f.mtime * 1000, zone)}` : ''}
                      {f.size > 0 ? `, ${packSize(f.size)}` : ''}
                    </span>
                  </span>
                </label>
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </Dialog>
  );
}
