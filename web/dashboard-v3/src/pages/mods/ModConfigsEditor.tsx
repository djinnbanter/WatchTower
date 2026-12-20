import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson, putJson } from '../../api/client';
import { afterModWrite, KEYS } from '../../api/keys';
import { Button } from '../../kit/Button';
import { Panel } from '../../kit/Panel';
import { Segmented } from '../../kit/Segmented';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import { formatBytes } from '../../kit/format';
import type {
  ModsConfigListFile,
  ModsConfigListResponse,
  ModsConfigReadResult,
  ModsConfigSaveResult,
  ModsConfigUndoResult,
} from './modsTypes';
import {
  FORM_REFUSAL_SENTENCE,
  UNDO_CONFIRM_SENTENCE,
  applyTomlValues,
  coerceFields,
  configErrorMessage,
  fieldsEqual,
  fieldsToRaw,
  filterConfigPathsForMod,
  flattenLeaves,
  isFormRefused,
  numberTextValid,
  setFieldValueByPath,
  tryEnterForm,
  undoClick,
  type TomlFormField,
} from './tomlForm';
import { ConfigSections } from './ConfigSections';
import { changedPaths, defaultValue, rangeError, resetToDefault } from './configForm';
import { NO_RIGHT_TITLE, type ModCapabilities } from './view';
import './mods-detail.css';

const MAX_CONFIG_BYTES = 512 * 1024;

export type ModConfigsEditorProps = {
  caps: ModCapabilities;
  /** Optional mod filter: when set, lists only config files under config/ matching this mod. */
  mod?: { id: string; modrinthSlug?: string } | null;
  /** Optional deep-linked or parent-selected path under config/. */
  preferredPath?: string | null;
  /** Hide the left file picker when another panel already lists the files. */
  hideFileList?: boolean;
  onSelectPath?: (path: string) => void;
  onSaved?: (path: string, message: string) => void;
  /** Tells the parent when the open file has edits that are not saved. */
  onDirtyChange?: (dirty: boolean) => void;
  /** Shown inside a dialog: the dialog title names the file, so the editor drops its own heading. */
  inDialog?: boolean;
};

function initialArrayMap(leaves: TomlFormField[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const leaf of leaves) {
    if (leaf.kind === 'array') {
      out[leaf.path] = JSON.stringify(leaf.value ?? []);
    }
  }
  return out;
}

function isValidTomlArrayValue(v: unknown): boolean {
  if (!Array.isArray(v)) return false;
  return v.every((item) => {
    if (item === null || item === undefined) return false;
    if (typeof item === 'boolean' || typeof item === 'string') return true;
    if (typeof item === 'number') return Number.isFinite(item);
    if (Array.isArray(item)) return isValidTomlArrayValue(item);
    return false;
  });
}

function utf8Bytes(text: string): number {
  return new TextEncoder().encode(text).length;
}

export function ModConfigsEditor({
  caps,
  mod,
  preferredPath,
  hideFileList = false,
  onSelectPath,
  onSaved,
  onDirtyChange,
  inDialog = false,
}: ModConfigsEditorProps) {
  const qc = useQueryClient();
  const toast = useToast();

  const [selectedPath, setSelectedPath] = useState<string | null>(preferredPath ?? null);
  const [mode, setMode] = useState<'form' | 'raw'>('raw');
  const [draft, setDraft] = useState('');
  const [baseText, setBaseText] = useState('');
  const [loadedContent, setLoadedContent] = useState('');
  const [fields, setFields] = useState<TomlFormField[]>([]);
  const [initialFields, setInitialFields] = useState<TomlFormField[]>([]);
  const [arrayDrafts, setArrayDrafts] = useState<Record<string, string>>({});
  const [arrayErrors, setArrayErrors] = useState<Record<string, string>>({});
  const [undoAsking, setUndoAsking] = useState(false);
  const [localSavedPaths, setLocalSavedPaths] = useState<Record<string, boolean>>({});
  const [clientError, setClientError] = useState<string | null>(null);
  const [loadedKey, setLoadedKey] = useState<string>('');

  const listQ = useQuery({
    queryKey: KEYS.modsConfigs,
    queryFn: () => getJson<ModsConfigListResponse>('/api/mods/configs'),
    enabled: caps.canConfig,
    retry: false,
  });

  const allFiles = useMemo<ModsConfigListFile[]>(
    () => (Array.isArray(listQ.data?.files) ? listQ.data.files : []),
    [listQ.data],
  );

  const visibleFiles = useMemo(() => {
    if (!mod) return allFiles;
    return filterConfigPathsForMod(allFiles, {
      id: mod.id,
      modrinth_slug: mod.modrinthSlug,
    });
  }, [allFiles, mod]);

  useEffect(() => {
    if (preferredPath) {
      setSelectedPath(preferredPath);
      return;
    }
    if (!mod) return;
    setSelectedPath((prev) => {
      if (prev && visibleFiles.some((f) => f.path === prev)) return prev;
      return visibleFiles[0]?.path ?? null;
    });
  }, [preferredPath, mod, visibleFiles]);

  useEffect(() => {
    if (mod || selectedPath) return;
    if (visibleFiles[0]) {
      setSelectedPath(visibleFiles[0].path);
    }
  }, [mod, selectedPath, visibleFiles]);

  const bodyQ = useQuery({
    queryKey: selectedPath ? KEYS.modsConfigFile(selectedPath) : ['mods-config-file', 'none'],
    queryFn: () => getJson<ModsConfigReadResult>('/api/mods/configs', { path: selectedPath! }),
    enabled: caps.canConfig && Boolean(selectedPath),
    retry: false,
    // A focus refetch must not replace edits the user has not saved.
    refetchOnWindowFocus: false,
  });

  useEffect(() => {
    setUndoAsking(false);
    setClientError(null);
  }, [selectedPath]);

  useEffect(() => {
    if (!selectedPath || !bodyQ.data || bodyQ.data.path !== selectedPath) return;
    // Reload only when the file itself changed (path or mtime), never on a plain refetch.
    const key = `${bodyQ.data.path}:${bodyQ.data.mtime}`;
    if (key === loadedKey) return;
    setLoadedKey(key);

    const content = bodyQ.data.content ?? '';
    setDraft(content);
    setBaseText(content);
    setLoadedContent(content);
    setClientError(null);

    const serverFields = coerceFields(bodyQ.data.fields);
    const localForm = tryEnterForm(content);
    const canUseForm =
      selectedPath.toLowerCase().endsWith('.toml') &&
      bodyQ.data.editor === 'form' &&
      localForm !== null;

    if (canUseForm) {
      const nextFields = serverFields.length > 0 ? serverFields : localForm.fields;
      setFields(nextFields);
      setInitialFields(nextFields);
      setArrayDrafts(initialArrayMap(flattenLeaves(nextFields)));
      setArrayErrors({});
      setMode('form');
    } else {
      setFields([]);
      setInitialFields([]);
      setArrayDrafts({});
      setArrayErrors({});
      setMode('raw');
    }
  }, [selectedPath, bodyQ.data, bodyQ.dataUpdatedAt, loadedKey]);

  const saveM = useMutation({
    mutationFn: (payload: { path: string; expected_mtime: number; content: string }) =>
      putJson<ModsConfigSaveResult>('/api/mods/configs', payload),
    onSuccess: async (_res, vars) => {
      setLocalSavedPaths((prev) => ({ ...prev, [vars.path]: true }));
      setUndoAsking(false);
      await afterModWrite(qc, mod?.id);
      const msg = `Saved ${vars.path}. WatchTower kept a backup for undo.`;
      toast.show({ id: `cfg-save:${vars.path}`, text: msg });
      onSaved?.(vars.path, msg);
    },
  });

  const undoM = useMutation({
    mutationFn: (targetPath: string) =>
      postJson<ModsConfigUndoResult>('/api/mods/configs/undo', { path: targetPath }),
    onSuccess: async (_res, targetPath) => {
      setLocalSavedPaths((prev) => {
        const next = { ...prev };
        delete next[targetPath];
        return next;
      });
      setUndoAsking(false);
      await afterModWrite(qc, mod?.id);
      const msg = `Restored previous version of ${targetPath}.`;
      toast.show({ id: `cfg-undo:${targetPath}`, text: msg });
      onSaved?.(targetPath, msg);
    },
  });

  const leaves = useMemo(() => flattenLeaves(fields), [fields]);

  const dirtyNow =
    mode === 'form' && fields.length > 0
      ? !fieldsEqual(fields, initialFields) ||
        Object.keys(arrayErrors).length > 0 ||
        leaves.some((l) => (l.kind === 'integer' || l.kind === 'number') && l.raw !== undefined && !numberTextValid(l.kind, l.raw))
      : draft !== loadedContent;
  useEffect(() => {
    onDirtyChange?.(dirtyNow);
  }, [dirtyNow, onDirtyChange]);
  useEffect(() => () => onDirtyChange?.(false), [onDirtyChange]);

  if (!caps.canConfig) {
    return (
      <Panel title="Config editor" level={3}>
        <EmptyState title="Config editing is restricted">
          {caps.configBlockedTitle ?? NO_RIGHT_TITLE}
        </EmptyState>
      </Panel>
    );
  }

  if (listQ.isPending && !listQ.data) {
    return (
      <Panel title="Config editor" level={3}>
        <LoadingState what="config files" />
      </Panel>
    );
  }

  if (listQ.isError) {
    const errInfo = configErrorMessage(listQ.error);
    if (errInfo.isDisabled) {
      return (
        <Panel title="Config editor" level={3}>
          <EmptyState title="Config editing is turned off">{errInfo.message}</EmptyState>
        </Panel>
      );
    }
    return (
      <Panel title="Config editor" level={3}>
        <ErrorState
          error={listQ.error}
          action={
            <Button kind="ghost" small onClick={() => void listQ.refetch()}>
              Try again
            </Button>
          }
        />
      </Panel>
    );
  }

  if (visibleFiles.length === 0) {
    return (
      <Panel title="Config editor" level={3}>
        <EmptyState title={allFiles.length === 0 ? 'No config files found' : 'No config files for this mod'}>
          {allFiles.length === 0
            ? 'WatchTower looks for mod config files under config/.'
            : 'WatchTower did not find a file under config/ matching this mod.'}
        </EmptyState>
      </Panel>
    );
  }

  const listRow = visibleFiles.find((f) => f.path === selectedPath) ?? allFiles.find((f) => f.path === selectedPath);
  const fileData = bodyQ.data;
  const expectedMtime =
    bodyQ.isSuccess && typeof fileData?.mtime === 'number' && Number.isFinite(fileData.mtime)
      ? fileData.mtime
      : typeof listRow?.mtime === 'number' && Number.isFinite(listRow.mtime)
        ? listRow.mtime
        : null;

  const isToml = Boolean(selectedPath && selectedPath.toLowerCase().endsWith('.toml'));
  const canEnterForm = isToml && tryEnterForm(draft) !== null;
  const changedSet = changedPaths(fields, initialFields);
  const badNumber = leaves.some(
    (l) =>
      (l.kind === 'integer' || l.kind === 'number') &&
      ((l.raw !== undefined && !numberTextValid(l.kind, l.raw)) ||
        (changedSet.has(l.path) && rangeError(l, l.raw ?? String(l.value ?? '')) !== null)),
  );
  const badArray = Object.keys(arrayErrors).length > 0;
  const formAvailable = fields.length > 0;
  const showRefusal = isToml && isFormRefused(draft);

  const isDirty =
    mode === 'form' && formAvailable
      ? !fieldsEqual(fields, initialFields) || badArray || badNumber
      : draft !== loadedContent;

  const hasBackup = Boolean(listRow?.has_backup || (selectedPath && localSavedPaths[selectedPath]));

  const mutationErrRaw = saveM.isError ? saveM.error : undoM.isError ? undoM.error : null;
  const mutationErrInfo = mutationErrRaw ? configErrorMessage(mutationErrRaw) : null;
  const bodyErrInfo = bodyQ.isError ? configErrorMessage(bodyQ.error) : null;

  function pickPath(nextPath: string) {
    saveM.reset();
    undoM.reset();
    setClientError(null);
    setSelectedPath(nextPath);
    onSelectPath?.(nextPath);
  }

  function handleModeSwitch(nextMode: string) {
    if (nextMode !== 'form' && nextMode !== 'raw') return;
    setClientError(null);
    if (nextMode === mode) return;
    if (nextMode === 'form') {
      const parsed = tryEnterForm(draft);
      if (!parsed) {
        setClientError(FORM_REFUSAL_SENTENCE);
        return;
      }
      setFields(parsed.fields);
      setBaseText(draft);
      setArrayDrafts(initialArrayMap(flattenLeaves(parsed.fields)));
      setArrayErrors({});
      setMode('form');
      return;
    }
    if (formAvailable) {
      try {
        const nextRaw = fieldsToRaw(baseText, fields);
        setDraft(nextRaw);
      } catch (e) {
        setClientError(e instanceof Error ? e.message : 'Could not convert form edits to text.');
        return;
      }
    }
    setMode('raw');
  }

  function handleArrayInput(leaf: TomlFormField, text: string) {
    saveM.reset();
    setArrayDrafts((prev) => ({ ...prev, [leaf.path]: text }));
    try {
      const parsed = JSON.parse(text);
      if (!isValidTomlArrayValue(parsed)) {
        setArrayErrors((prev) => ({ ...prev, [leaf.path]: 'Use a JSON array of strings, numbers, or booleans.' }));
        return;
      }
      setArrayErrors((prev) => {
        const next = { ...prev };
        delete next[leaf.path];
        return next;
      });
      setFields((prev) => setFieldValueByPath(prev, leaf.path, parsed));
    } catch {
      setArrayErrors((prev) => ({ ...prev, [leaf.path]: 'Enter a valid JSON array, for example ["a", "b"].' }));
    }
  }

  function handleReset(leaf: TomlFormField) {
    saveM.reset();
    const dv = defaultValue(leaf);
    if (!dv) return;
    setFields((prev) => resetToDefault(prev, leaf.path));
    if (leaf.kind === 'array') {
      setArrayDrafts((prev) => ({ ...prev, [leaf.path]: JSON.stringify(dv.value) }));
      setArrayErrors((prev) => {
        const next = { ...prev };
        delete next[leaf.path];
        return next;
      });
    }
  }

  function handleSave() {
    if (!selectedPath || expectedMtime === null || badNumber || badArray) return;
    setClientError(null);
    saveM.reset();
    let content = draft;
    if (mode === 'form' && formAvailable) {
      try {
        content = applyTomlValues(baseText, fields);
      } catch (e) {
        setClientError(e instanceof Error ? e.message : 'Could not apply form values.');
        return;
      }
    }
    if (utf8Bytes(content) > MAX_CONFIG_BYTES) {
      setClientError('This file is larger than 512 KB and cannot be saved from WatchTower.');
      return;
    }
    saveM.mutate({ path: selectedPath, expected_mtime: expectedMtime, content });
  }

  function handleReloadFile() {
    if (!selectedPath) return;
    saveM.reset();
    undoM.reset();
    setClientError(null);
    setLoadedKey('');
    void listQ.refetch();
    void bodyQ.refetch();
  }

  const editorPanel = (
    <Panel flush level={3}>
      <div className="md-cfg-head">
        <div>
          {inDialog ? null : (
            <h3 id="cf-h" className="md-cfg-path">
              {selectedPath ?? 'Select a config file'}
            </h3>
          )}
          <p className="md-muted" style={{ margin: inDialog ? 0 : '6px 0 0' }}>
            {bodyQ.isPending
              ? 'Loading file...'
              : fileData
                ? `${formatBytes(fileData.size)}${hasBackup ? ' · Backup available' : ''}${isDirty ? ' · Unsaved edits' : ''}`
                : 'Files under config/ only.'}
          </p>
        </div>
        {isToml && (canEnterForm || mode === 'form') ? (
          <Segmented
            label="Editor view"
            items={[
              { id: 'form', label: 'Form' },
              { id: 'raw', label: 'File' },
            ]}
            value={mode}
            onChange={handleModeSwitch}
          />
        ) : null}
      </div>

      {bodyQ.isPending ? (
        <div style={{ padding: '16px 24px' }}>
          <LoadingState what="config file" />
        </div>
      ) : bodyErrInfo ? (
        <div style={{ padding: '16px 24px' }}>
          {bodyErrInfo.isDisabled ? (
            <EmptyState title="Config editing is turned off">{bodyErrInfo.message}</EmptyState>
          ) : (
            <ErrorState
              error={bodyQ.error}
              action={
                <Button kind="ghost" small onClick={handleReloadFile}>
                  Try again
                </Button>
              }
            />
          )}
        </div>
      ) : (
        <>
          {(fileData?.secret_hint ||
            (fileData?.parse_warnings && fileData.parse_warnings.length > 0) ||
            showRefusal ||
            clientError ||
            mutationErrInfo) && (
            <div className="md-cfg-alerts">
              {fileData?.secret_hint ? (
                <div className="md-callout md-callout-warn" role="note">
                  <div className="md-callout-head">
                    <Tag tone="needs">Sensitive text</Tag>
                    <strong>This file may hold a password, token, or API key.</strong>
                  </div>
                  <p className="md-muted" style={{ margin: 0 }}>
                    Keep secrets out of screenshots and public support bundles.
                  </p>
                </div>
              ) : null}

              {showRefusal ? (
                <div className="md-callout" role="status">
                  <p style={{ margin: 0, fontSize: '14px', color: 'var(--body)' }}>
                    {FORM_REFUSAL_SENTENCE}
                  </p>
                </div>
              ) : null}

              {fileData?.parse_warnings && fileData.parse_warnings.length > 0 ? (
                <div className="md-callout md-callout-warn" role="status">
                  {fileData.parse_warnings.map((w) => (
                    <p key={w} style={{ margin: 0, fontSize: '14px', color: 'var(--body)' }}>
                      {w}
                    </p>
                  ))}
                </div>
              ) : null}

              {clientError ? (
                <div className="md-callout md-callout-serious" role="alert">
                  <p style={{ margin: 0, fontSize: '14px', color: 'var(--serious)' }}>
                    {clientError}
                  </p>
                </div>
              ) : null}

              {mutationErrInfo ? (
                <div className="md-callout md-callout-serious" role="alert">
                  <p style={{ margin: 0, fontSize: '14px', color: 'var(--serious)' }}>
                    {mutationErrInfo.message}
                  </p>
                  {mutationErrInfo.isConflict ? (
                    <div>
                      <Button kind="ghost" small onClick={handleReloadFile}>
                        Reload file
                      </Button>
                    </div>
                  ) : null}
                </div>
              ) : null}
            </div>
          )}

          {mode === 'form' && formAvailable ? (
            <ConfigSections
              fields={fields}
              initialFields={initialFields}
              arrayDrafts={arrayDrafts}
              arrayErrors={arrayErrors}
              onSet={(path, value, raw) => {
                saveM.reset();
                setFields((prev) => setFieldValueByPath(prev, path, value, raw));
              }}
              onArray={handleArrayInput}
              onReset={handleReset}
            />
          ) : (
            <textarea
              aria-label={`Raw contents of ${selectedPath ?? 'config file'}`}
              className="md-cfg-textarea"
              value={draft}
              spellCheck={false}
              rows={16}
              onChange={(e) => {
                saveM.reset();
                setClientError(null);
                setDraft(e.target.value);
              }}
            />
          )}

          <div className="md-cfg-foot">
            <div className="md-cfg-actions">
              <Button
                kind="primary"
                small
                disabled={
                  !selectedPath ||
                  expectedMtime === null ||
                  saveM.isPending ||
                  undoM.isPending ||
                  badNumber ||
                  badArray ||
                  !isDirty
                }
                aria-busy={saveM.isPending || undefined}
                onClick={handleSave}
              >
                {saveM.isPending ? 'Saving...' : 'Save'}
              </Button>

              {undoAsking ? (
                <>
                  <span className="md-muted">{UNDO_CONFIRM_SENTENCE}</span>
                  <Button
                    kind="ghost"
                    small
                    disabled={undoM.isPending}
                    onClick={() => setUndoAsking(false)}
                  >
                    Cancel
                  </Button>
                  <Button
                    kind="danger"
                    small
                    disabled={!selectedPath || undoM.isPending}
                    aria-busy={undoM.isPending || undefined}
                    onClick={() => {
                      if (!selectedPath) return;
                      undoClick(true, {
                        ask: () => undefined,
                        run: () => undoM.mutate(selectedPath),
                      });
                    }}
                  >
                    {undoM.isPending ? 'Restoring...' : 'Confirm undo'}
                  </Button>
                </>
              ) : (
                <Button
                  kind="ghost"
                  small
                  disabled={!selectedPath || !hasBackup || undoM.isPending || saveM.isPending}
                  onClick={() => {
                    undoClick(false, {
                      ask: () => setUndoAsking(true),
                      run: () => undefined,
                    });
                  }}
                >
                  Undo
                </Button>
              )}
            </div>

            <span className="md-muted" role="status" aria-live="polite">
              {badNumber || badArray
                ? 'Fix the highlighted field before saving.'
                : isDirty
                  ? `${changedSet.size > 0 ? `${changedSet.size} ${changedSet.size === 1 ? 'setting' : 'settings'} changed. ` : 'Unsaved edits. '}WatchTower keeps a backup when you save.`
                  : 'Changes take effect on the next server restart.'}
            </span>
          </div>
        </>
      )}
    </Panel>
  );

  if (hideFileList) {
    return inDialog ? <div className="md-cfg-in-dialog">{editorPanel}</div> : editorPanel;
  }

  return (
    <div className="md-cfg-layout">
      <Panel title="Config files" note={`${visibleFiles.length}`} flush level={3}>
        <ul className="md-cfg-list">
          {visibleFiles.map((file) => {
            const active = file.path === selectedPath;
            return (
              <li key={file.path}>
                <button
                  type="button"
                  className="md-cfg-item-btn"
                  aria-current={active ? 'true' : 'false'}
                  onClick={() => pickPath(file.path)}
                >
                  <span className="md-mono" style={{ display: 'block', color: 'var(--ink)' }}>
                    {file.path}
                  </span>
                  <span className="md-muted" style={{ display: 'block', fontSize: '13px', marginTop: '2px' }}>
                    {formatBytes(file.size)}
                    {file.has_backup || localSavedPaths[file.path] ? ' · Backup ready' : ''}
                    {file.secret_hint ? ' · Secret hint' : ''}
                  </span>
                </button>
              </li>
            );
          })}
        </ul>
      </Panel>
      {editorPanel}
    </div>
  );
}
