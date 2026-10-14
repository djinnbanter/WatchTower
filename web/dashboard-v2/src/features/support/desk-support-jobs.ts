export type SupportIncludes = {
  includeLogs: boolean;
  includeCrashes: boolean;
  includeSpark: boolean;
  includeStores: boolean;
};

export type SupportPresetId = 'QUICK' | 'SERVER_TRIAGE' | 'WATCHTOWER_BUG' | 'FULL_EVIDENCE';

function asRecord(value: unknown): Record<string, unknown> {
  return value != null && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};
}

function asArray(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

function str(value: unknown): string {
  return value != null ? String(value) : '';
}

function finiteSize(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function categoryForPreset(preset: SupportPresetId): string {
  if (preset === 'WATCHTOWER_BUG') return 'watchtower_bug';
  if (preset === 'SERVER_TRIAGE' || preset === 'FULL_EVIDENCE') return 'server_lag';
  return 'other';
}

export function includesForPreset(preset: SupportPresetId): SupportIncludes {
  switch (preset) {
    case 'QUICK':
      return {
        includeLogs: true,
        includeCrashes: false,
        includeSpark: false,
        includeStores: true,
      };
    case 'WATCHTOWER_BUG':
      return {
        includeLogs: true,
        includeCrashes: true,
        includeSpark: false,
        includeStores: true,
      };
    case 'SERVER_TRIAGE':
    case 'FULL_EVIDENCE':
      return {
        includeLogs: true,
        includeCrashes: true,
        includeSpark: true,
        includeStores: true,
      };
  }
}

export function estimateCatalogBytes(
  catalog: Record<string, unknown> | null,
  includes: SupportIncludes,
): number | null {
  if (catalog == null) return null;

  let total = 0;

  if (includes.includeLogs) {
    for (const row of asArray(catalog.logs)) {
      const size = finiteSize(asRecord(row).size);
      if (size != null) total += size;
    }
  }

  if (includes.includeCrashes) {
    for (const row of asArray(catalog.crashes)) {
      const size = finiteSize(asRecord(row).size);
      if (size != null) total += size;
    }
  }

  if (includes.includeSpark) {
    for (const row of asArray(catalog.spark)) {
      const size = finiteSize(asRecord(row).size);
      if (size != null) total += size;
    }
  }

  if (includes.includeStores) {
    const stores = asRecord(catalog.stores);
    for (const key of Object.keys(stores)) {
      const row = asRecord(stores[key]);
      if (row.present !== true) continue;
      const size = finiteSize(row.size);
      if (size != null) total += size;
    }
  }

  return total;
}

export function composePayloadFromIncludes(
  preset: SupportPresetId,
  includes: SupportIncludes,
  catalog: Record<string, unknown> | null,
  extra?: { quality_gate_override?: boolean },
): Record<string, unknown> {
  const logs = asArray(catalog?.logs);
  const crashes = asArray(catalog?.crashes);
  const spark = asArray(catalog?.spark);

  const payload: Record<string, unknown> = {
    preset,
    category: categoryForPreset(preset),
    include_logs: includes.includeLogs,
    include_crashes: includes.includeCrashes,
    include_spark: includes.includeSpark,
    include_ops: includes.includeStores,
    include_settings: includes.includeStores,
    log_mode: preset === 'FULL_EVIDENCE' ? 'full' : 'tail',
  };

  if (includes.includeLogs) {
    payload.logs = logs.map((l) => str(asRecord(l).name)).filter((name) => name !== '');
  }

  if (includes.includeCrashes) {
    payload.crash_files = crashes
      .map((c) => {
        const row = asRecord(c);
        return str(row.file || row.name);
      })
      .filter((file) => file !== '');
  }

  if (includes.includeSpark) {
    payload.spark_paths = spark
      .map((s) => {
        const row = asRecord(s);
        return str(row.path || row.name);
      })
      .filter((path) => path !== '');
  }

  if (extra?.quality_gate_override) {
    payload.quality_gate_override = true;
  }

  return payload;
}

export function qualityWarningFromGate(gate: Record<string, unknown> | null): string | null {
  if (gate == null) return null;
  for (const row of asArray(gate.checks)) {
    const check = asRecord(row);
    if (str(check.status).toLowerCase() === 'warn') {
      const message = str(check.message);
      return message || null;
    }
  }
  return null;
}

export function discordSummaryLines(
  preset: SupportPresetId,
  includes: SupportIncludes,
  estimateBytes: number | null,
  identity: { loader?: string; port?: string },
): string {
  const lines: string[] = [
    `**Preset:** ${preset}`,
    `**Estimated size:** ${estimateBytes != null ? `${estimateBytes} B` : '—'}`,
    `**Logs:** ${includes.includeLogs ? 'yes' : 'no'}`,
    `**Crashes:** ${includes.includeCrashes ? 'yes' : 'no'}`,
    `**Spark:** ${includes.includeSpark ? 'yes' : 'no'}`,
    `**Stores:** ${includes.includeStores ? 'yes' : 'no'}`,
  ];

  const loader = str(identity.loader).trim();
  if (loader) lines.push(`**Loader:** ${loader}`);

  const port = str(identity.port).trim();
  if (port) lines.push(`**Port:** ${port}`);

  return lines.join('\n');
}
