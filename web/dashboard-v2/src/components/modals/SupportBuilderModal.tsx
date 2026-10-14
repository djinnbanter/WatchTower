import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Plate } from '../Plate';
import { HashMeter } from '../charts';
import { MetaButton } from '@/components/ui/desk';
import {
  Dialog,
  DialogContent,
  DialogTitle,
} from '@/components/ui/dialog';
import {
  Download,
  Copy,
  Check,
  Shield,
} from 'lucide-react';
import { asRecord, cn, str } from '@/lib/utils';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { loaderSubline } from '@/lib/desk-status';
import {
  includesForPreset,
  estimateCatalogBytes,
  composePayloadFromIncludes,
  qualityWarningFromGate,
  discordSummaryLines,
  type SupportPresetId,
  type SupportIncludes,
} from '@/features/support/desk-support-jobs';
import { useCanComposeSupport, useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';

export const SUPPORT_PRESETS = [
  {
    id: 'QUICK',
    label: 'Quick',
    hint: 'Small pack: versions, ops snapshot, recent log tail.',
  },
  {
    id: 'SERVER_TRIAGE',
    label: 'Server issue',
    hint: 'Logs, last crashes, Spark if present.',
  },
  {
    id: 'WATCHTOWER_BUG',
    label: 'WatchTower bug',
    hint: 'Config, state, light evidence for a WatchTower issue.',
  },
  {
    id: 'FULL_EVIDENCE',
    label: 'Full evidence',
    hint: 'Everything at full detail. Often large.',
  },
] as const;

const DISCORD_LIMIT = 10 * 1024 * 1024;
const EMAIL_LIMIT = 25 * 1024 * 1024;

function formatBytes(n: number) {
  if (!Number.isFinite(n) || n < 0) return '-';
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(1)} MB`;
}

async function waitForZipReady(timeoutMs = 120_000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    const data = asRecord(await api.reportsStatus());
    if (data.zip_ready) return;
    if (data.running === false && data.success === false) {
      throw new Error(str(data.message, 'Support compose failed'));
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error('Timed out waiting for support bundle');
}

export function SupportBuilderModal({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const [preset, setPreset] = useState<SupportPresetId>('QUICK');
  const [includes, setIncludes] = useState<SupportIncludes>(() => includesForPreset('QUICK'));
  const [catalog, setCatalog] = useState<Record<string, unknown> | null>(null);
  const [gateWarning, setGateWarning] = useState('');
  const [awaitingOverride, setAwaitingOverride] = useState(false);
  const [building, setBuilding] = useState(false);
  const [error, setError] = useState('');
  const [copied, setCopied] = useState(false);
  const canWrite = useCanWrite();
  const canComposeSupport = useCanComposeSupport();
  const canCompose = canWrite && canComposeSupport;

  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false, enabled: open });
  const settingsQ = useQuery({
    queryKey: keys.settings,
    queryFn: api.settings,
    retry: false,
    enabled: open,
  });

  useEffect(() => {
    if (!open) return;
    let cancelled = false;
    void (async () => {
      setError('');
      setGateWarning('');
      setAwaitingOverride(false);
      setBuilding(false);
      setCatalog(null);
      setPreset('QUICK');
      setIncludes(includesForPreset('QUICK'));
      try {
        const data = asRecord(await api.supportCatalog());
        if (cancelled) return;
        setCatalog(data);
      } catch (err) {
        if (!cancelled) {
          setCatalog(null);
          setError(err instanceof Error ? err.message : 'Could not load support catalog');
        }
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [open]);

  const estimate = useMemo(
    () => estimateCatalogBytes(catalog, includes),
    [catalog, includes],
  );

  const catalogReady = catalog != null;
  const discordPct =
    estimate != null && Number.isFinite(estimate)
      ? Math.min(100, Math.round((estimate / DISCORD_LIMIT) * 100))
      : null;
  const emailPct =
    estimate != null && Number.isFinite(estimate)
      ? Math.min(100, Math.round((estimate / EMAIL_LIMIT) * 100))
      : null;

  const handlePresetSelect = (id: SupportPresetId) => {
    setPreset(id);
    setIncludes(includesForPreset(id));
    setGateWarning('');
    setAwaitingOverride(false);
  };

  const handleDownload = async () => {
    setBuilding(true);
    setError('');
    try {
      const payload = composePayloadFromIncludes(
        preset,
        includes,
        catalog,
        awaitingOverride ? { quality_gate_override: true } : undefined,
      );
      if (!awaitingOverride) {
        const warning = qualityWarningFromGate(asRecord(await api.supportQualityGate(payload)));
        if (warning) {
          setGateWarning(warning);
          setAwaitingOverride(true);
          return;
        }
      }
      await api.supportCompose(payload);
      await waitForZipReady();
      const blob = await api.supportBundleDownload();
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `watchtower-support-${Date.now()}.zip`;
      a.click();
      URL.revokeObjectURL(url);
      setGateWarning('');
      setAwaitingOverride(false);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Build failed');
    } finally {
      setBuilding(false);
    }
  };

  const handleCopyMarkdown = () => {
    const facts = asRecord(factsQ.data);
    const settings = asRecord(settingsQ.data);
    const loader = loaderSubline(facts, {}).trim();
    const portRaw = settings.dashboard_port ?? settings.port;
    const port = portRaw != null && String(portRaw).trim() !== '' ? String(portRaw).trim() : '';
    void navigator.clipboard.writeText(
      discordSummaryLines(preset, includes, estimate, {
        ...(loader ? { loader } : {}),
        ...(port ? { port } : {}),
      }),
    );
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-2xl border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-0 rounded-none text-foreground shadow-2xl">
        <div className="border-b border-border p-4 bg-[color:var(--wt-bg3)]">
          <div className="flex items-center gap-2">
            <span className="h-2 w-2 rounded-full bg-primary shrink-0" />
            <DialogTitle className="font-heading text-base font-semibold">
              Compose Support Bundle
            </DialogTitle>
          </div>
          <p className="mt-1 font-mono text-xs text-muted-foreground">
            Redacted diagnostic snapshot for sharing with mod authors, hosting support, or WatchTower issues.
          </p>
        </div>

        <div className="space-y-4 p-5">
          {error ? (
            <p className="font-mono text-xs text-[color:var(--wt-danger)]" role="alert">
              {error}
            </p>
          ) : null}
          {gateWarning ? (
            <p className="font-mono text-xs text-[color:var(--wt-warn)]" role="status">
              {gateWarning}
            </p>
          ) : null}

          {/* Preset Buttons */}
          <div>
            <label className="wt-meta text-muted-foreground text-xs block mb-2 font-bold">Preset Template</label>
            <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
              {SUPPORT_PRESETS.map((p) => (
                <button
                  key={p.id}
                  type="button"
                  onClick={() => handlePresetSelect(p.id)}
                  className={cn(
                    'border p-2.5 text-left transition-colors cursor-pointer',
                    preset === p.id
                      ? 'bg-[color:var(--wt-accent-soft)] border-primary text-primary font-semibold'
                      : 'border-border bg-[color:var(--wt-bg0)] hover:bg-[color:var(--wt-bg2)] text-muted-foreground',
                  )}
                >
                  <p className="font-heading text-xs font-semibold">{p.label}</p>
                  <p className="mt-1 font-mono text-[0.65rem] line-clamp-2 leading-tight text-muted-foreground">
                    {p.hint}
                  </p>
                </button>
              ))}
            </div>
          </div>

          {/* Size Budgeting */}
          <Plate className="p-3 bg-[color:var(--wt-bg0)]">
            <div className="flex items-center justify-between">
              <span className="wt-meta text-muted-foreground text-xs font-bold">Estimated Size</span>
              <span className="font-mono text-xs font-bold text-foreground">
                {estimate == null ? '—' : formatBytes(estimate)}
              </span>
            </div>
            {estimate == null ? (
              <p className="mt-1 font-mono text-xs text-muted-foreground">Catalog unavailable.</p>
            ) : null}
            <div className="mt-3 grid grid-cols-2 gap-4">
              <div>
                <div className="flex justify-between font-mono text-xs text-muted-foreground">
                  <span>Discord Limit (10 MB)</span>
                  <span>{discordPct != null ? `${discordPct}%` : '—'}</span>
                </div>
                <HashMeter
                  value={discordPct ?? 0}
                  ink={discordPct != null && discordPct > 90 ? 'var(--wt-danger)' : 'var(--wt-ok)'}
                  className="mt-1"
                />
              </div>
              <div>
                <div className="flex justify-between font-mono text-xs text-muted-foreground">
                  <span>Email Limit (25 MB)</span>
                  <span>{emailPct != null ? `${emailPct}%` : '—'}</span>
                </div>
                <HashMeter
                  value={emailPct ?? 0}
                  ink={emailPct != null && emailPct > 90 ? 'var(--wt-danger)' : 'var(--wt-ok)'}
                  className="mt-1"
                />
              </div>
            </div>
          </Plate>

          {/* File Inclusions */}
          <div>
            <label className="wt-meta text-muted-foreground text-xs block mb-2 font-bold">Package Contents</label>
            <div className="grid grid-cols-2 gap-2 text-xs font-mono">
              <label className="flex items-center gap-2 border border-border bg-[color:var(--wt-bg0)] p-2 cursor-pointer hover:bg-[color:var(--wt-bg2)]">
                <input
                  type="checkbox"
                  checked={includes.includeLogs}
                  onChange={(e) =>
                    setIncludes((prev) => ({ ...prev, includeLogs: e.target.checked }))
                  }
                  className="rounded-none border-border"
                />
                <span>Logs (Tail ~2000 lines)</span>
              </label>

              <label className="flex items-center gap-2 border border-border bg-[color:var(--wt-bg0)] p-2 cursor-pointer hover:bg-[color:var(--wt-bg2)]">
                <input
                  type="checkbox"
                  checked={includes.includeCrashes}
                  onChange={(e) =>
                    setIncludes((prev) => ({ ...prev, includeCrashes: e.target.checked }))
                  }
                  className="rounded-none border-border"
                />
                <span>Crash Reports (Last 3)</span>
              </label>

              <label className="flex items-center gap-2 border border-border bg-[color:var(--wt-bg0)] p-2 cursor-pointer hover:bg-[color:var(--wt-bg2)]">
                <input
                  type="checkbox"
                  checked={includes.includeSpark}
                  onChange={(e) =>
                    setIncludes((prev) => ({ ...prev, includeSpark: e.target.checked }))
                  }
                  className="rounded-none border-border"
                />
                <span>Spark Profiler Snapshot</span>
              </label>

              <label className="flex items-center gap-2 border border-border bg-[color:var(--wt-bg0)] p-2 cursor-pointer hover:bg-[color:var(--wt-bg2)]">
                <input
                  type="checkbox"
                  checked={includes.includeStores}
                  onChange={(e) =>
                    setIncludes((prev) => ({ ...prev, includeStores: e.target.checked }))
                  }
                  className="rounded-none border-border"
                />
                <span>Ops Cache & Configs</span>
              </label>
            </div>
          </div>

          {/* Redaction Notice */}
          <div className="border border-[color:var(--wt-line)] p-3 text-xs font-mono text-muted-foreground flex items-start gap-2 bg-[color:var(--wt-bg0)]">
            <Shield size={16} className="text-[color:var(--wt-ok)] shrink-0 mt-0.5" />
            <p>
              <strong>Automatic Redaction Active:</strong> Player IP addresses, auth tokens, passwords, and private server paths are automatically stripped before writing the archive.
            </p>
          </div>
        </div>

        {/* Footer */}
        <div className="flex items-center justify-between border-t border-border p-4 bg-[color:var(--wt-bg3)]">
          <MetaButton type="button" onClick={handleCopyMarkdown} className="text-xs">
            {copied ? <Check size={13} className="mr-1.5 inline" /> : <Copy size={13} className="mr-1.5 inline" />}
            {copied ? 'Copied Summary!' : 'Copy Discord Summary'}
          </MetaButton>

          <div className="flex items-center gap-2">
            <MetaButton type="button" onClick={() => onOpenChange(false)} className="text-xs">
              Cancel
            </MetaButton>
            <button
              type="button"
              onClick={() => void handleDownload()}
              disabled={building || !catalogReady || !canCompose}
              title={canCompose ? undefined : VIEW_ONLY_TITLE}
              className="bg-primary text-primary-foreground font-heading text-xs px-4 py-2 hover:bg-primary/90 transition-colors flex items-center gap-1.5 cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
            >
              <Download size={13} />
              {building ? 'Composing...' : awaitingOverride ? 'Compose anyway' : 'Download .ZIP'}
            </button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}
