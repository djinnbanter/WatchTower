import { useMemo, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import type { WireModrinthStatus } from '../../api/wire.gen';
import { postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ConfirmDialog } from '../../kit/ConfirmDialog';
import { Disclosure } from '../../kit/Disclosure';
import { errorText, formatAgo } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import type { ModCapabilities, ModCatalogItem } from './view';
import { CLEAR_CONFIRM_TEXT, clearCacheView } from './modrinthClear';
import { modrinthTabView, notFoundNames } from './updatesView';
import './mods-modrinth.css';

export type ModsModrinthPanelProps = {
  status?: WireModrinthStatus;
  mods: ModCatalogItem[];
  caps: ModCapabilities;
  scanBusy: boolean;
  scanError: string | null;
  onScan: () => void;
};

export function ModsModrinthPanel({ status, mods, caps, scanBusy, scanError, onScan }: ModsModrinthPanelProps) {
  const view = useMemo(() => modrinthTabView(status), [status]);
  const missing = useMemo(() => notFoundNames(mods), [mods]);
  const busy = scanBusy || view.running;
  const { session } = useSession();
  const qc = useQueryClient();
  const clear = clearCacheView({ role: session?.role, scanRunning: busy });
  const [asking, setAsking] = useState(false);
  const [clearing, setClearing] = useState(false);
  const [clearError, setClearError] = useState<string | null>(null);

  async function clearCache() {
    setClearing(true);
    setClearError(null);
    try {
      await postJson('/api/modrinth/cache/clear', {});
      await qc.invalidateQueries({ queryKey: KEYS.modrinthStatus });
      setAsking(false);
    } catch (err) {
      const copy = errorText(err);
      setClearError(`${copy.title} ${copy.detail}`);
      setAsking(false);
    } finally {
      setClearing(false);
    }
  }

  if (!view.enabled) {
    return (
      <Panel title="Modrinth">
        <p className="mm-off" role="status">
          Modrinth lookup is off.{' '}
          <Link href={hrefFor('settings', { panel: 'internet' })} className="mp-link">
            Turn it on in Settings, Internet use
          </Link>
          .
        </p>
      </Panel>
    );
  }

  const last = view.lastScanIso ? `Last scan ${formatAgo(view.lastScanIso, new Date())}.` : 'No scan has finished yet.';

  return (
    <Panel title="Modrinth">
      <div className="mm-body" aria-live="polite">
        <div className="mm-top">
          <div className="mm-top-text">
            {view.running ? (
              <div className="mm-run">
                <p className="mm-stage">
                  {view.stageText}
                  {view.progress ? ` (${view.progress.done} of ${view.progress.total} jars)` : ''}
                  {view.etaText ? `, ${view.etaText.toLowerCase()}` : ''}
                </p>
                {view.progress ? (
                  <div
                    className="k-meter-track"
                    role="progressbar"
                    aria-label="Modrinth scan progress"
                    aria-valuenow={view.progress.done}
                    aria-valuemin={0}
                    aria-valuemax={view.progress.total}
                  >
                    <span className="k-meter-fill k-meter-good" style={{ width: `${view.progress.pct}%` }} />
                  </div>
                ) : null}
              </div>
            ) : (
              <p className="mm-last">{last}</p>
            )}
          </div>
          <div className="mm-actions">
          <Button
            kind="primary"
            disabled={!caps.canWrite || busy}
            aria-busy={busy || undefined}
            title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
            onClick={onScan}
          >
            {busy ? 'Scanning' : 'Scan now'}
          </Button>
          {clear.show ? (
            <Button kind="ghost" disabled={clear.disabled} title={clear.title} onClick={() => setAsking(true)}>
              Clear cache
            </Button>
          ) : null}
          </div>
        </div>
        {view.error ? (
          <p className="mp-error" role="alert">
            {view.error}
          </p>
        ) : null}
        {clearError ? (
          <p className="mp-error" role="alert">
            Could not clear the cache. {clearError}
          </p>
        ) : null}
        {scanError ? (
          <p className="mp-error" role="alert">
            Could not start the scan. {scanError}
          </p>
        ) : null}

        {view.headline.length > 0 ? (
          <dl className="mm-stats">
            {view.headline.map((s) => (
              <div key={s.label} className="mm-stat">
                <dd className="mm-num">{s.value}</dd>
                <dt className="mm-label">{s.label}</dt>
              </div>
            ))}
          </dl>
        ) : null}

        {view.details.length > 0 ? (
          <Disclosure summary="Scan details">
            <dl className="mm-details">
              {view.details.map((s) => (
                <div key={s.label} className="mm-detail">
                  <dt>{s.label}</dt>
                  <dd>{s.value}</dd>
                </div>
              ))}
            </dl>
          </Disclosure>
        ) : null}

        {missing.length > 0 ? (
          <Disclosure summary={`Not found on Modrinth (${missing.length})`}>
            <ul className="mm-missing">
              {missing.map((n) => (
                <li key={n}>{n}</li>
              ))}
            </ul>
          </Disclosure>
        ) : null}
      </div>
      <ConfirmDialog
        open={asking}
        title="Clear the Modrinth cache?"
        confirmLabel="Clear cache and look up"
        busy={clearing}
        busyLabel="Clearing"
        onConfirm={() => void clearCache()}
        onCancel={() => setAsking(false)}
      >
        {CLEAR_CONFIRM_TEXT}
      </ConfirmDialog>
    </Panel>
  );
}
