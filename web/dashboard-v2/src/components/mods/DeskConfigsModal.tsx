import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import { asArray, asRecord, bool, num, str } from '@/lib/utils';
import { filterConfigPathsForMod } from '@/features/mods/config-paths';
import {
  applyTomlValues,
  flattenLeaves,
  setFieldValueByPath,
  type TomlFormField,
} from '@/features/mods/toml-form';
import { MetaButton } from '@/components/ui/desk';
import { Plate } from '../Plate';
import { useCanEditConfigs, VIEW_ONLY_TITLE } from '@/app/permissions';

type ConfigFileRow = {
  path: string;
  mtime: number;
  has_backup: boolean;
};

function coerceFields(raw: unknown): TomlFormField[] {
  return asArray<Record<string, unknown>>(raw).map((row) => ({
    kind: str(row.kind) as TomlFormField['kind'],
    key: str(row.key),
    path: str(row.path),
    section: str(row.section),
    value: row.value,
    hint: row.hint != null ? str(row.hint) : undefined,
    children: row.children != null ? coerceFields(row.children) : undefined,
  }));
}

function errMessage(e: unknown): string {
  return (e as Error)?.message || 'Request failed';
}

function finiteMtime(v: unknown): number | null {
  return typeof v === 'number' && Number.isFinite(v) ? v : null;
}

export function DeskConfigsModal({
  open,
  onClose,
  mod,
  preferredPath,
}: {
  open: boolean;
  onClose: () => void;
  mod: { id: string; modrinth_slug?: string | null } | null;
  preferredPath?: string | null;
}) {
  const qc = useQueryClient();
  const canEditConfigs = useCanEditConfigs();
  const readOnlyTitle = canEditConfigs ? undefined : VIEW_ONLY_TITLE;
  const [path, setPath] = useState<string | null>(null);
  const [draft, setDraft] = useState('');
  const [fields, setFields] = useState<TomlFormField[]>([]);
  const [mode, setMode] = useState<'form' | 'raw'>('raw');

  const listQ = useQuery({
    queryKey: keys.modsConfigs,
    queryFn: api.modsConfigsList,
    enabled: open,
    retry: false,
  });

  const bodyQ = useQuery({
    queryKey: path ? keys.modsConfig(path) : keys.modsConfig('none'),
    queryFn: () => api.modsConfigRead(path!),
    enabled: open && !!path,
    retry: false,
  });

  const saveM = useMutation({
    mutationFn: (payload: { path: string; expected_mtime: number; content: string }) =>
      api.modsConfigSave(payload),
    onSuccess: async (_body, vars) => {
      for (const key of invalidate.afterModsConfigSave) {
        void qc.invalidateQueries({ queryKey: key });
      }
      void qc.invalidateQueries({ queryKey: keys.modsConfig(vars.path) });
    },
  });

  const undoM = useMutation({
    mutationFn: (p: string) => api.modsConfigUndo(p),
    onSuccess: async (_body, p) => {
      for (const key of invalidate.afterModsConfigSave) {
        void qc.invalidateQueries({ queryKey: key });
      }
      void qc.invalidateQueries({ queryKey: keys.modsConfig(p) });
    },
  });

  const allFiles = useMemo((): ConfigFileRow[] => {
    const raw = asArray<Record<string, unknown>>(asRecord(listQ.data).files || listQ.data);
    return raw
      .map((row) => ({
        path: str(row.path),
        mtime: num(row.mtime),
        has_backup: bool(row.has_backup),
      }))
      .filter((row) => row.path);
  }, [listQ.data]);

  const files = useMemo(() => {
    if (!mod) return allFiles;
    return filterConfigPathsForMod(allFiles, mod);
  }, [allFiles, mod]);

  useEffect(() => {
    if (!open) {
      setPath(null);
      setDraft('');
      setFields([]);
      setMode('raw');
    }
  }, [open]);

  useEffect(() => {
    setPath(null);
  }, [mod?.id]);

  useEffect(() => {
    if (!open || path) return;
    if (preferredPath) {
      setPath(preferredPath);
      return;
    }
    if (files[0]) setPath(files[0].path);
  }, [open, path, files, preferredPath]);

  useEffect(() => {
    if (!open || !path || !bodyQ.data) return;
    const rec = asRecord(bodyQ.data);
    setDraft(str(rec.content || rec.text));
    const nextFields = coerceFields(rec.fields);
    setFields(nextFields);
    setMode(nextFields.length ? 'form' : 'raw');
  }, [open, path, bodyQ.data]);

  if (!open) return null;

  const listRow = files.find((f) => f.path === path) ?? allFiles.find((f) => f.path === path);
  const bodyRec = asRecord(bodyQ.data);
  const rawListRow = asArray<Record<string, unknown>>(asRecord(listQ.data).files || listQ.data).find(
    (r) => str(r.path) === path,
  );
  const expected_mtime = bodyQ.isSuccess
    ? (finiteMtime(bodyRec.mtime) ?? finiteMtime(rawListRow?.mtime))
    : null;
  const canSave = expected_mtime != null;
  const formAvailable = fields.length > 0;
  const leaves = formAvailable ? flattenLeaves(fields) : [];
  const actionError = saveM.isError
    ? errMessage(saveM.error)
    : undoM.isError
      ? errMessage(undoM.error)
      : null;
  const listError = listQ.isError ? errMessage(listQ.error) : null;
  const bodyError = bodyQ.isError ? errMessage(bodyQ.error) : null;
  const emptyCopy =
    allFiles.length === 0 ? 'No config files.' : files.length === 0 ? 'No config files for this mod.' : null;

  function handleClose() {
    setPath(null);
    onClose();
  }

  function handleSave() {
    if (!path || !bodyQ.isSuccess || expected_mtime == null) return;
    let content = draft;
    if (mode === 'form' && formAvailable) {
      try {
        content = applyTomlValues(str(bodyRec.content || bodyRec.text), fields);
      } catch {
        content = draft;
      }
    }
    saveM.mutate({ path, expected_mtime, content });
  }

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
      <Plate className="flex max-h-[85vh] w-full max-w-4xl flex-col overflow-hidden">
        <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-3">
          <div>
            <h2 className="m-0 font-mono text-sm font-bold uppercase tracking-wider">
              Config{mod ? ` · ${mod.id}` : ''}
            </h2>
            <p className="m-0 mt-0.5 font-mono text-xs text-[color:var(--wt-text-low)]">
              {path || 'Select a file'}
            </p>
          </div>
          <MetaButton type="button" onClick={handleClose} className="text-xs">
            Close
          </MetaButton>
        </div>

        {listError ? (
          <p className="m-0 px-4 py-3 font-mono text-xs text-rose-400">{listError}</p>
        ) : listQ.isLoading ? (
          <p className="m-0 px-4 py-8 text-center font-mono text-xs text-muted-foreground">Loading config…</p>
        ) : emptyCopy ? (
          <Plate className="m-4 p-8 text-center font-mono text-xs text-muted-foreground">{emptyCopy}</Plate>
        ) : (
          <div className="grid min-h-0 flex-1 grid-cols-1 md:grid-cols-[14rem_1fr]">
            <ul className="max-h-[55vh] overflow-y-auto border-b border-[color:var(--wt-line)] md:border-b-0 md:border-r">
              {files.map((row) => (
                <li key={row.path}>
                  <button
                    type="button"
                    onClick={() => setPath(row.path)}
                    className={`w-full px-3 py-2 text-left font-mono text-[0.7rem] ${
                      path === row.path
                        ? 'bg-primary/15 text-foreground'
                        : 'text-[color:var(--wt-text-low)] hover:bg-[color:var(--wt-bg1)] hover:text-foreground'
                    }`}
                  >
                    {row.path.replace(/^config\//, '')}
                  </button>
                </li>
              ))}
            </ul>

            <div className="flex min-h-0 flex-col gap-2 overflow-y-auto p-4">
              {formAvailable ? (
                <div className="flex gap-1">
                  <MetaButton
                    type="button"
                    onClick={() => setMode('form')}
                    className={`text-xs ${mode === 'form' ? 'bg-accent text-accent-foreground font-semibold' : ''}`}
                  >
                    Form
                  </MetaButton>
                  <MetaButton
                    type="button"
                    onClick={() => {
                      try {
                        setDraft(applyTomlValues(str(bodyRec.content), fields));
                      } catch {
                        /* keep draft */
                      }
                      setMode('raw');
                    }}
                    className={`text-xs ${mode === 'raw' ? 'bg-accent text-accent-foreground font-semibold' : ''}`}
                  >
                    Raw
                  </MetaButton>
                </div>
              ) : null}

              {bodyQ.isLoading ? (
                <p className="m-0 font-mono text-xs text-muted-foreground">Loading file…</p>
              ) : bodyError ? (
                <p className="m-0 font-mono text-xs text-rose-400">{bodyError}</p>
              ) : mode === 'form' && formAvailable ? (
                <div className="space-y-2">
                  {leaves.map((leaf) => (
                    <label key={leaf.path} className="flex items-center justify-between gap-3 font-mono text-xs">
                      <span className="min-w-0 truncate text-foreground" title={leaf.path}>
                        {leaf.path}
                      </span>
                      {leaf.kind === 'bool' ? (
                        <input
                          type="checkbox"
                          checked={leaf.value === true}
                          disabled={!canEditConfigs}
                          title={readOnlyTitle}
                          onChange={(e) => setFields(setFieldValueByPath(fields, leaf.path, e.target.checked))}
                          className="rounded-none border-border"
                        />
                      ) : leaf.kind === 'integer' || leaf.kind === 'number' ? (
                        <input
                          type="number"
                          value={typeof leaf.value === 'number' ? leaf.value : 0}
                          step={leaf.kind === 'integer' ? 1 : 'any'}
                          disabled={!canEditConfigs}
                          title={readOnlyTitle}
                          onChange={(e) => {
                            const n = Number(e.target.value);
                            setFields(
                              setFieldValueByPath(
                                fields,
                                leaf.path,
                                Number.isFinite(n) ? (leaf.kind === 'integer' ? Math.trunc(n) : n) : 0,
                              ),
                            );
                          }}
                          className="w-28 border border-border bg-card p-1 text-right font-mono text-xs focus:border-primary focus:outline-none"
                        />
                      ) : (
                        <input
                          type="text"
                          value={
                            leaf.kind === 'array'
                              ? JSON.stringify(leaf.value ?? [])
                              : String(leaf.value ?? '')
                          }
                          disabled={!canEditConfigs}
                          title={readOnlyTitle}
                          onChange={(e) => {
                            if (leaf.kind === 'array') {
                              try {
                                setFields(setFieldValueByPath(fields, leaf.path, JSON.parse(e.target.value)));
                              } catch {
                                /* keep */
                              }
                              return;
                            }
                            setFields(setFieldValueByPath(fields, leaf.path, e.target.value));
                          }}
                          className="min-w-0 flex-1 border border-border bg-card p-1 font-mono text-xs focus:border-primary focus:outline-none"
                        />
                      )}
                    </label>
                  ))}
                </div>
              ) : (
                <textarea
                  value={draft}
                  disabled={!canEditConfigs}
                  title={readOnlyTitle}
                  onChange={(e) => setDraft(e.target.value)}
                  rows={16}
                  className="w-full border border-border bg-card p-3 font-mono text-xs leading-relaxed text-foreground focus:border-primary focus:outline-none"
                />
              )}
            </div>
          </div>
        )}

        {actionError ? (
          <p className="m-0 border-t border-[color:var(--wt-line)] px-4 py-2 font-mono text-xs text-rose-400">
            {actionError}
          </p>
        ) : null}

        <div className="flex items-center justify-end gap-2 border-t border-[color:var(--wt-line)] px-4 py-3">
          <MetaButton
            type="button"
            disabled={!canEditConfigs || !path || undoM.isPending || !listRow?.has_backup}
            title={canEditConfigs ? undefined : VIEW_ONLY_TITLE}
            onClick={() => path && undoM.mutate(path)}
            className="text-xs"
          >
            {undoM.isPending ? 'Restoring…' : 'Undo'}
          </MetaButton>
          <MetaButton
            type="button"
            disabled={!canEditConfigs || !path || saveM.isPending || !!emptyCopy || !canSave || bodyQ.isError}
            title={canEditConfigs ? undefined : VIEW_ONLY_TITLE}
            onClick={handleSave}
            className="text-xs font-bold"
          >
            {saveM.isPending ? 'Saving…' : 'Save'}
          </MetaButton>
        </div>
      </Plate>
    </div>
  );
}
