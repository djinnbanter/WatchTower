import { useState, type FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { errorText, formatAgo } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import { Tag } from '../../kit/Tag';
import type {
  ModForensicsClassResult,
  ModForensicsCorruptResult,
  ModForensicsPackageResult,
  ModForensicsStatus,
} from './modsTypes';
import type { ModCapabilities } from './view';
import './mods-panels.css';
import './mods-problems.css';

function failText(err: unknown): string {
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

const INDEX_LABEL: Record<string, string> = {
  ready: 'Ready',
  building: 'Being built',
};

export function indexLabel(state: string, stale: boolean): string {
  if (stale) return 'Out of date';
  return INDEX_LABEL[state] ?? 'Not built yet';
}

export type ModsAdvancedToolsProps = {
  caps: ModCapabilities;
  onSelectMod: (modId: string) => void;
  forensicsStatus?: ModForensicsStatus;
  onFindClass?: (className: string, includeNested: boolean) => Promise<ModForensicsClassResult>;
  onFindPackage?: (pkg: string) => Promise<ModForensicsPackageResult>;
  onScanCorrupt?: () => Promise<ModForensicsCorruptResult>;
};

function ModLink({ id, onSelect }: { id?: string; onSelect: (id: string) => void }) {
  if (!id) return null;
  return (
    <button type="button" className="md-mod-link" onClick={() => onSelect(id)}>
      {id}
    </button>
  );
}

/** Folded tools for finding which jar owns a class or package, and for checking jars for damage. */
export function ModsAdvancedTools({
  caps,
  onSelectMod,
  forensicsStatus: statusOverride,
  onFindClass,
  onFindPackage,
  onScanCorrupt,
}: ModsAdvancedToolsProps) {
  const qc = useQueryClient();
  const statusQ = useQuery({
    queryKey: KEYS.modsForensicsStatus,
    queryFn: () => getJson<ModForensicsStatus>('/api/mods/forensics/status'),
    enabled: statusOverride === undefined,
  });
  const status = statusOverride ?? statusQ.data;

  const [classQuery, setClassQuery] = useState('');
  const [includeNested, setIncludeNested] = useState(true);
  const [classBusy, setClassBusy] = useState(false);
  const [classResult, setClassResult] = useState<ModForensicsClassResult | null>(null);
  const [classError, setClassError] = useState<string | null>(null);

  const [pkgQuery, setPkgQuery] = useState('');
  const [pkgBusy, setPkgBusy] = useState(false);
  const [pkgResult, setPkgResult] = useState<ModForensicsPackageResult | null>(null);
  const [pkgError, setPkgError] = useState<string | null>(null);

  const [corruptBusy, setCorruptBusy] = useState(false);
  const [corruptResult, setCorruptResult] = useState<ModForensicsCorruptResult | null>(null);
  const [corruptError, setCorruptError] = useState<string | null>(null);

  async function findClass(e: FormEvent) {
    e.preventDefault();
    const q = classQuery.trim();
    if (!caps.canWrite || !q || classBusy) return;
    setClassBusy(true);
    setClassError(null);
    try {
      setClassResult(
        onFindClass
          ? await onFindClass(q, includeNested)
          : await postJson<ModForensicsClassResult>('/api/mods/forensics/find-class', {
              class: q,
              include_nested: includeNested,
            }),
      );
    } catch (err) {
      setClassError(failText(err));
    } finally {
      setClassBusy(false);
    }
  }

  async function findPackage(e: FormEvent) {
    e.preventDefault();
    const q = pkgQuery.trim();
    if (!caps.canWrite || !q || pkgBusy) return;
    setPkgBusy(true);
    setPkgError(null);
    try {
      setPkgResult(
        onFindPackage
          ? await onFindPackage(q)
          : await postJson<ModForensicsPackageResult>('/api/mods/forensics/find-package', { package: q }),
      );
    } catch (err) {
      setPkgError(failText(err));
    } finally {
      setPkgBusy(false);
    }
  }

  async function checkJars() {
    if (!caps.canWrite || corruptBusy) return;
    setCorruptBusy(true);
    setCorruptError(null);
    try {
      setCorruptResult(
        onScanCorrupt
          ? await onScanCorrupt()
          : await postJson<ModForensicsCorruptResult>('/api/mods/forensics/scan-corrupt', {}),
      );
      void qc.invalidateQueries({ queryKey: KEYS.modsForensicsStatus });
    } catch (err) {
      setCorruptError(failText(err));
    } finally {
      setCorruptBusy(false);
    }
  }

  const now = new Date();
  const building = (r: { state?: string; refreshing?: boolean }) => r.state === 'building' || r.refreshing;

  return (
    <Panel>
      <Disclosure summary="Advanced tools">
        <div className="md-stack mp-tools-body">
          <p className="md-muted-note">
            For when a crash or log line names a Java class and you want to know which mod it belongs to.
          </p>

          {status ? (
            <div className="md-prob-head">
              <Tag tone={status.index.state === 'ready' && !status.index.stale ? 'good' : 'needs'}>
                Jar search: {indexLabel(status.index.state, Boolean(status.index.stale))}
              </Tag>
              <span className="md-muted-note">
                {status.index.jar_count} jars, {status.index.entry_count.toLocaleString('en-US')} files indexed
                {status.index.built_at ? `, built ${formatAgo(status.index.built_at, now)}` : ''}
              </span>
            </div>
          ) : statusQ.isError ? (
            <p className="md-inline-error" role="alert">
              {failText(statusQ.error)}
            </p>
          ) : (
            <p className="md-muted-note">Loading the jar search status.</p>
          )}

          {status && !status.config.mod_forensics_scan ? (
            <p className="md-muted-note">Jar search is turned off in the server settings.</p>
          ) : null}
          {!caps.canWrite ? (
            <p className="md-muted-note">View-only accounts cannot use these tools.</p>
          ) : null}

          <div className="md-forensics-grid">
            <form className="md-forensics-form" onSubmit={(e) => void findClass(e)}>
              <label>
                <span className="md-forensics-label">Which jar has this class?</span>
                <input
                  type="text"
                  className="md-input md-input-mono"
                  value={classQuery}
                  disabled={!caps.canWrite || classBusy}
                  onChange={(e) => setClassQuery(e.target.value)}
                  placeholder="com.example.SomeClass"
                />
              </label>
              <label className="k-toggle">
                <input
                  type="checkbox"
                  checked={includeNested}
                  disabled={!caps.canWrite || classBusy}
                  onChange={() => setIncludeNested((v) => !v)}
                />
                <span>Look inside jars bundled in other jars</span>
              </label>
              <div className="md-forensics-row">
                <Button
                  type="submit"
                  kind="ghost"
                  small
                  disabled={!caps.canWrite || classBusy || !classQuery.trim()}
                  title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
                >
                  {classBusy ? 'Searching' : 'Find the jar'}
                </Button>
              </div>
              <div className="md-forensics-result" aria-live="polite">
                {classError ? (
                  <p className="md-inline-error" role="alert">
                    {classError}
                  </p>
                ) : classResult ? (
                  <>
                    <p>{classResult.message || `${classResult.matches.length} matching jars`}</p>
                    {building(classResult) ? (
                      <p className="md-muted-note">The jar search is still being built. Try again in a moment.</p>
                    ) : null}
                    {classResult.matches.length > 0 ? (
                      <ul className="md-match-list">
                        {classResult.matches.map((m, idx) => (
                          <li key={`${m.jar}-${m.inner_path ?? m.class_name ?? idx}`} className="md-match-item">
                            <div className="md-prob-head">
                              <span className="md-mono">{m.jar}</span>
                              <ModLink id={m.mod_id} onSelect={onSelectMod} />
                            </div>
                            {m.inner_path || m.class_name ? (
                              <span className="md-change-meta">{m.inner_path || m.class_name}</span>
                            ) : null}
                            {m.nested_path ? <span className="md-change-meta">Inside {m.nested_path}</span> : null}
                          </li>
                        ))}
                      </ul>
                    ) : null}
                  </>
                ) : (
                  <p className="md-muted-note">Paste a class name from a crash or log line.</p>
                )}
              </div>
            </form>

            <form className="md-forensics-form" onSubmit={(e) => void findPackage(e)}>
              <label>
                <span className="md-forensics-label">Which jar has this package?</span>
                <input
                  type="text"
                  className="md-input md-input-mono"
                  value={pkgQuery}
                  disabled={!caps.canWrite || pkgBusy}
                  onChange={(e) => setPkgQuery(e.target.value)}
                  placeholder="com.simibubi.create"
                />
              </label>
              <div className="md-forensics-row">
                <Button
                  type="submit"
                  kind="ghost"
                  small
                  disabled={!caps.canWrite || pkgBusy || !pkgQuery.trim()}
                  title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
                >
                  {pkgBusy ? 'Searching' : 'Find the jar'}
                </Button>
              </div>
              <div className="md-forensics-result" aria-live="polite">
                {pkgError ? (
                  <p className="md-inline-error" role="alert">
                    {pkgError}
                  </p>
                ) : pkgResult ? (
                  <>
                    <p>{pkgResult.message || `${pkgResult.matches.length} matching jars`}</p>
                    {building(pkgResult) ? (
                      <p className="md-muted-note">The jar search is still being built. Try again in a moment.</p>
                    ) : null}
                    {pkgResult.matches.length > 0 ? (
                      <ul className="md-match-list">
                        {pkgResult.matches.map((m, idx) => (
                          <li key={`${m.jar}-${m.package_path ?? m.package ?? idx}`} className="md-match-item">
                            <div className="md-prob-head">
                              <span className="md-mono">{m.jar}</span>
                              <ModLink id={m.mod_id} onSelect={onSelectMod} />
                              {typeof m.match_count === 'number' ? (
                                <Tag tone="neutral">
                                  {m.match_count} {m.match_count === 1 ? 'class' : 'classes'}
                                </Tag>
                              ) : null}
                            </div>
                            {m.package_path || m.package ? (
                              <span className="md-change-meta">{m.package_path || m.package}</span>
                            ) : null}
                            {m.nested_path ? <span className="md-change-meta">Inside {m.nested_path}</span> : null}
                          </li>
                        ))}
                      </ul>
                    ) : null}
                  </>
                ) : (
                  <p className="md-muted-note">Paste the start of a package name.</p>
                )}
              </div>
            </form>
          </div>

          <div className="md-forensics-form">
            <div className="md-forensics-row">
              <Button
                kind="ghost"
                small
                disabled={!caps.canWrite || corruptBusy}
                title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
                onClick={() => void checkJars()}
              >
                {corruptBusy ? 'Checking jars' : 'Check for damaged jars'}
              </Button>
              <span className="md-muted-note">Looks for mod jars that will not open or have an unreadable mod list.</span>
            </div>
            {corruptError || corruptResult ? (
              <div className="md-forensics-result" aria-live="polite">
                {corruptError ? (
                  <p className="md-inline-error" role="alert">
                    {corruptError}
                  </p>
                ) : corruptResult ? (
                  <>
                    <p>
                      {corruptResult.corrupt_count === 0
                        ? 'No damaged jars found.'
                        : `${corruptResult.corrupt_count} damaged ${corruptResult.corrupt_count === 1 ? 'jar' : 'jars'} found.`}
                    </p>
                    {corruptResult.corrupt.length > 0 ? (
                      <ul className="md-match-list">
                        {corruptResult.corrupt.map((hit, idx) => (
                          <li key={`${hit.jar ?? hit.path ?? idx}`} className="md-match-item">
                            <div className="md-prob-head">
                              <span className="md-mono">{hit.jar || hit.path || 'Unknown jar'}</span>
                              <ModLink id={hit.mod_id} onSelect={onSelectMod} />
                            </div>
                            {hit.reason || hit.error ? <p>{hit.reason || hit.error}</p> : null}
                            {hit.detail ? <p className="md-muted-note">{hit.detail}</p> : null}
                          </li>
                        ))}
                      </ul>
                    ) : null}
                  </>
                ) : null}
              </div>
            ) : null}
          </div>
        </div>
      </Disclosure>
    </Panel>
  );
}
