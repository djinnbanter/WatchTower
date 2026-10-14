import { useCallback, useEffect, useState, type JSX } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Sparkles } from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Plate } from '@/components/Plate';
import {
  LOOKBACK_PRESET_DAYS,
  clampLookbackDays,
  daysToHours,
  hoursToLookbackSelection,
} from '@/features/wizard/lookback-days';
import { patchSetupWizard, readSetupWizard } from '@/features/wizard/persist';
import { asRecord, bool, cn, num } from '@/lib/utils';

const PRESET_LABELS: Record<(typeof LOOKBACK_PRESET_DAYS)[number], string> = {
  1: 'Recent',
  7: 'This week',
  30: 'This month',
};

function lookbackHoursFromSettings(data: Record<string, unknown>): number | undefined {
  const raw = data.lookback_hours;
  return typeof raw === 'number' && Number.isFinite(raw) ? raw : undefined;
}

export function OnboardingOptionsStep({
  onRegisterSave,
  onReadyChange,
}: {
  onRegisterSave: (fn: (() => Promise<boolean>) | null) => void;
  onReadyChange: (ready: boolean) => void;
}): JSX.Element {
  const queryClient = useQueryClient();
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });

  const [days, setDays] = useState(() =>
    clampLookbackDays(readSetupWizard()?.baselineDays ?? 1),
  );
  const [customMode, setCustomMode] = useState(() => {
    const d = clampLookbackDays(readSetupWizard()?.baselineDays ?? 1);
    return !(LOOKBACK_PRESET_DAYS as readonly number[]).includes(d);
  });
  const [customDraft, setCustomDraft] = useState(() =>
    String(clampLookbackDays(readSetupWizard()?.baselineDays ?? 1)),
  );
  const [hydrated, setHydrated] = useState(false);
  const [modrinthLookup, setModrinthLookup] = useState(false);
  const [modrinthAutoScan, setModrinthAutoScan] = useState(false);
  const [sparkModLoaded, setSparkModLoaded] = useState(false);
  const [sparkEnabled, setSparkEnabled] = useState(false);
  const [sparkAutoCapture, setSparkAutoCapture] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (hydrated || !settingsQ.isSuccess) return;
    const data = asRecord(settingsQ.data);
    const sel = hoursToLookbackSelection(lookbackHoursFromSettings(data));
    setDays(sel.days);
    setCustomMode(sel.kind === 'custom');
    setCustomDraft(String(sel.days));
    setModrinthLookup(bool(data.modrinth_lookup));
    setModrinthAutoScan(bool(data.modrinth_auto_scan_on_mod_changes));
    setSparkModLoaded(bool(data.spark_mod_loaded));
    setSparkEnabled(bool(data.spark_enabled));
    setSparkAutoCapture(bool(data.spark_auto_capture_on_lag));
    setHydrated(true);
  }, [hydrated, settingsQ.isSuccess, settingsQ.data]);

  useEffect(() => {
    onReadyChange(hydrated);
  }, [hydrated, onReadyChange]);

  const save = useCallback(async (): Promise<boolean> => {
    if (!hydrated) return false;
    const d = customMode ? clampLookbackDays(num(Number(customDraft), days)) : days;
    setError('');
    try {
      const payload: Record<string, unknown> = {
        lookbackHours: daysToHours(d),
        modrinthLookup,
        modrinthAutoScanOnModChanges: modrinthLookup ? modrinthAutoScan : false,
      };
      if (sparkModLoaded) {
        payload.sparkEnabled = sparkEnabled;
        payload.sparkAutoCaptureOnLag = sparkEnabled && sparkAutoCapture;
      }
      await api.saveSettings(payload);
      await queryClient.invalidateQueries({ queryKey: keys.settings });
      patchSetupWizard({ baselineDays: d });
      return true;
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not save settings.');
      return false;
    }
  }, [
    hydrated,
    customMode,
    customDraft,
    days,
    modrinthLookup,
    modrinthAutoScan,
    sparkModLoaded,
    sparkEnabled,
    sparkAutoCapture,
    queryClient,
  ]);

  useEffect(() => {
    onRegisterSave(save);
    return () => onRegisterSave(null);
  }, [onRegisterSave, save]);

  const selectDays = (next: number, asCustom: boolean) => {
    const d = clampLookbackDays(next);
    setCustomMode(asCustom);
    setCustomDraft(String(d));
    setDays(d);
  };

  return (
    <div className="space-y-5">
      <div>
        <span className="wt-meta text-primary font-bold">Scan settings</span>
        <h2 className="mt-1 wt-display text-xl">How far back should the first scan look?</h2>
      </div>

      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        Live charts and Scanning start from now. This window only covers logs and crashes for the
        first baseline. A longer window means a slower first scan on a big pack.
      </p>

      <div className="grid grid-cols-3 gap-3" role="radiogroup" aria-label="Baseline history window">
        {LOOKBACK_PRESET_DAYS.map((preset) => (
          <button
            key={preset}
            type="button"
            onClick={() => selectDays(preset, false)}
            className={cn(
              'border p-3 text-left transition-colors cursor-pointer',
              !customMode && days === preset
                ? 'border-primary bg-[color:var(--wt-accent-soft)] text-primary font-semibold'
                : 'border-border bg-[color:var(--wt-bg0)] hover:bg-[color:var(--wt-bg2)] text-muted-foreground',
            )}
          >
            <p className="font-heading text-sm font-semibold">{PRESET_LABELS[preset]}</p>
            <p className="mt-1 font-mono text-[0.68rem] leading-tight text-muted-foreground">
              {preset} day{preset === 1 ? '' : 's'}
            </p>
          </button>
        ))}
      </div>

      <label className="flex items-start gap-3 border border-border bg-[color:var(--wt-bg0)] p-3">
        <input
          type="radio"
          className="mt-1"
          name="onboarding-baseline-lookback"
          checked={customMode}
          onChange={() => selectDays(clampLookbackDays(num(Number(customDraft), days)), true)}
        />
        <span className="min-w-0 flex-1">
          <span className="font-heading text-sm font-semibold text-foreground">Custom</span>
          <span className="mt-1 flex items-center gap-2 font-mono text-[0.68rem] text-muted-foreground">
            <input
              type="number"
              min={1}
              max={30}
              className="w-20 border border-border bg-[color:var(--wt-bg0)] px-2 py-1 font-mono text-xs text-foreground focus:border-primary focus:outline-none"
              value={customDraft}
              onFocus={() => setCustomMode(true)}
              onChange={(e) => setCustomDraft(e.target.value)}
              onBlur={() => {
                const d = clampLookbackDays(num(Number(customDraft), days));
                setCustomDraft(String(d));
                selectDays(d, true);
              }}
            />
            days (1–30)
          </span>
        </span>
      </label>

      <Plate className="space-y-3 p-4">
        <p className="font-mono text-xs text-muted-foreground">
          Optional. WatchTower can identify mods on Modrinth by sending jar SHA-512 hashes. It never
          downloads jars. Leave this off if the host shouldn&apos;t call out.
        </p>
        <label className="flex items-start gap-3 border border-border bg-[color:var(--wt-bg0)] p-3 font-mono text-xs">
          <input
            type="checkbox"
            className="mt-1"
            checked={modrinthLookup}
            onChange={(e) => {
              const next = e.target.checked;
              setModrinthLookup(next);
              if (!next) setModrinthAutoScan(false);
            }}
          />
          <span>
            <strong className="text-foreground">Enable Modrinth lookup</strong>
            <span className="mt-0.5 block text-muted-foreground">
              Sends jar SHA-512 hashes to api.modrinth.com (no world, logs, or player data).
            </span>
          </span>
        </label>
        <label className="flex items-start gap-3 border border-border bg-[color:var(--wt-bg0)] p-3 font-mono text-xs">
          <input
            type="checkbox"
            className="mt-1"
            checked={modrinthAutoScan}
            disabled={!modrinthLookup}
            onChange={(e) => setModrinthAutoScan(e.target.checked)}
          />
          <span>
            <strong className="text-foreground">Auto-scan when mods change</strong>
            <span className="mt-0.5 block text-muted-foreground">
              After the first check, re-check Modrinth when jars are added or updated.
            </span>
          </span>
        </label>
      </Plate>

      <Plate className="space-y-3 p-4">
        <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
          <Sparkles size={15} className="text-primary" /> Spark companion
        </h3>
        {sparkModLoaded ? (
          <div className="space-y-3">
            <label className="flex items-start gap-3 border border-border bg-[color:var(--wt-bg0)] p-3 font-mono text-xs">
              <input
                type="checkbox"
                className="mt-1"
                checked={sparkEnabled}
                onChange={(e) => setSparkEnabled(e.target.checked)}
              />
              <span>
                <strong className="text-foreground">Spark enabled</strong>
                <span className="mt-0.5 block text-muted-foreground">
                  Let WatchTower collect lag profiles automatically.
                </span>
              </span>
            </label>
            <label className="flex items-start gap-3 border border-border bg-[color:var(--wt-bg0)] p-3 font-mono text-xs">
              <input
                type="checkbox"
                className="mt-1"
                checked={sparkAutoCapture}
                disabled={!sparkEnabled}
                onChange={(e) => setSparkAutoCapture(e.target.checked)}
              />
              <span>
                <strong className="text-foreground">Auto-capture Spark profile on lag spike</strong>
                <span className="mt-0.5 block text-muted-foreground">
                  Trigger /spark sampler automatically when MSPT stays high.
                </span>
              </span>
            </label>
          </div>
        ) : (
          <p className="font-mono text-xs text-muted-foreground leading-relaxed">
            Spark helps prove lag. WatchTower won&apos;t install it. Drop the jar in the mods folder
            if you want profiles.
          </p>
        )}
      </Plate>

      {error ? (
        <p className="font-mono text-xs text-[color:var(--wt-danger)]">{error}</p>
      ) : null}
    </div>
  );
}
