import { asArray, asRecord, num, str } from '@/lib/utils';

export type Phase = { id: string; label: string; sec: number | null };
export type Slowest = { phase: string; sec: number | null };
export type Warning = {
  id: string;
  title: string;
  detail: string;
  sample: string | null;
  link: 'logs' | 'mods' | 'configs';
  mod_id: string | null;
  /** Legacy grouped count — only when sample rows are missing. */
  count: number | null;
};
export type BootError = {
  mod_id: string;
  kind: string;
  blocking: boolean;
  title: string;
  detail: string;
};
export type Compare = { direction: string; delta_sec: number | null };
type BootHistoryPhase = { id: string; label: string; sec: number };
export type BootHistoryEntry = {
  done_at: string | null;
  total_sec: number;
  status: string;
  phases: BootHistoryPhase[];
};

export type BootProfile = {
  total_sec: number | null;
  vanilla_done_sec: number | null;
  wall_clock_sec: number | null;
  modernfix_sec: number | null;
  total_source: string;
  done_at: string | null;
  status: string;
  phases: Phase[];
  slowest: Slowest[];
  warnings: Warning[];
  warning_event_count: number;
  errors: BootError[];
  compare: Compare | null;
  boot_history: BootHistoryEntry[];
};

export function sanePhaseSec(sec: unknown, totalSec: number | null): number | null {
  const n = Number(sec);
  if (!Number.isFinite(n) || n < 0) return null;
  if (totalSec != null && Number.isFinite(totalSec) && totalSec > 0 && n > totalSec * 2) {
    return null;
  }
  return n;
}

function humanId(id: string) {
  if (!id) return '—';
  return id.replace(/_/g, ' ');
}

const WARNING_CATALOG: Record<
  string,
  { title: string; detail: string; link: Warning['link'] }
> = {
  recipe_parse: {
    title: 'Recipe parse failure',
    detail: 'A recipe failed to load during boot — often a datapack or mod recipe JSON issue.',
    link: 'mods',
  },
  recipe_missing: {
    title: 'Recipe parse failure',
    detail: 'A recipe failed to load during boot — often a datapack or mod recipe JSON issue.',
    link: 'mods',
  },
  registry_missing: {
    title: 'Missing registry entry',
    detail:
      'Something referenced an item, block, or entity that is not registered (missing mod or bad datapack).',
    link: 'mods',
  },
  loot_parse: {
    title: 'Loot table parse failure',
    detail: 'A loot table or datapack element could not be parsed while the world was loading.',
    link: 'logs',
  },
  postprocessing_spam: {
    title: 'World post-processing spam',
    detail: 'The server repeatedly tried to mark chunks for post-processing — usually noisy, rarely fatal.',
    link: 'logs',
  },
  client_on_server: {
    title: 'Client class on dedicated server',
    detail: 'A jar tried to load client-only Minecraft classes on the dedicated server.',
    link: 'mods',
  },
};

function warningMeta(id: string) {
  return (
    WARNING_CATALOG[id] ?? {
      title: humanId(id),
      detail: 'A known noisy pattern matched during the boot window.',
      link: 'logs' as const,
    }
  );
}

function errorTitle(kind: string) {
  switch (kind) {
    case 'mod_corrupt':
      return 'Corrupt or unreadable jar';
    case 'mod_runtime':
      return 'Runtime mod failure';
    case 'mod_load_failed':
      return 'Mod failed to load';
    case 'mod_load_dependency':
      return 'Missing dependency';
    case 'mod_load_script':
      return 'Script load failure';
    case 'loot_parse':
      return 'Loot parse failure';
    case 'recipe_missing_item':
    case 'recipe_format':
    case 'recipe_compat':
      return 'Recipe issue';
    default:
      return humanId(kind) || 'Mod load issue';
  }
}

function errorDetail(kind: string, blocking: boolean) {
  const base = (() => {
    switch (kind) {
      case 'mod_corrupt':
        return 'This jar looked corrupt or unreadable during boot.';
      case 'mod_runtime':
        return 'The mod threw errors while initializing or running at startup.';
      case 'mod_load_failed':
        return 'NeoForge reported this mod failed to load.';
      case 'mod_load_dependency':
        return 'A required dependency was missing or incompatible.';
      case 'mod_load_script':
        return 'A KubeJS/script pack failed while loading.';
      default:
        return 'Watchtower classified a serious boot-time mod error from the log.';
    }
  })();
  return blocking
    ? `${base} Marked blocking because the server may not have reached Done! cleanly.`
    : `${base} Non-blocking — the server still reached Done!.`;
}

function normalizeWarning(w: Record<string, unknown>): Warning {
  const id = str(w.id, 'warning');
  const meta = warningMeta(id);
  const hasSample = w.sample != null && str(w.sample).length > 0;
  return {
    id,
    title: str(w.title, meta.title),
    detail: str(w.detail, meta.detail),
    sample: hasSample ? str(w.sample) : null,
    link: (str(w.link, meta.link) as Warning['link']) || meta.link,
    mod_id: w.mod_id == null || !str(w.mod_id) ? null : str(w.mod_id),
    count: hasSample ? null : w.count == null ? 1 : num(w.count, 1),
  };
}

/** Expand legacy grouped `{id,count}` rows into individual display rows (no aggregation UI). */
function expandWarnings(raw: unknown): Warning[] {
  const rows = asArray<Record<string, unknown>>(raw).map(normalizeWarning);
  const hasSamples = rows.some((r) => r.sample);
  if (hasSamples) return rows.filter((r) => r.sample || !r.count);

  const expanded: Warning[] = [];
  for (const row of rows) {
    const n = Math.min(Math.max(row.count ?? 1, 1), 12);
    for (let i = 0; i < n; i++) {
      expanded.push({
        ...row,
        count: null,
        sample: null,
        detail:
          (row.count ?? 1) > 1 && i === 0
            ? `${row.detail} Seen ${row.count}× during this boot (showing first ${n}).`
            : row.detail,
      });
    }
  }
  return expanded;
}

function normalizeError(e: Record<string, unknown>): BootError {
  const kind = str(e.kind);
  const blocking = e.blocking === true;
  return {
    mod_id: str(e.mod_id, 'unknown'),
    kind,
    blocking,
    title: str(e.title, errorTitle(kind)),
    detail: str(e.detail, errorDetail(kind, blocking)),
  };
}

export function normalizeProfile(raw: unknown): BootProfile | null {
  const p = asRecord(raw);
  if (!Object.keys(p).length) return null;
  const total = p.total_sec == null ? null : num(p.total_sec);
  const wallClock = p.wall_clock_sec == null ? null : num(p.wall_clock_sec);
  const vanillaDone = p.vanilla_done_sec == null ? null : num(p.vanilla_done_sec);
  const modernFix = p.modernfix_sec == null ? null : num(p.modernfix_sec);
  const totalSource = str(p.total_source, 'unknown');
  // Phase bars end at Done — don't scale against ModernFix post-Done tail.
  const phaseBudget =
    wallClock != null && wallClock > 0
      ? wallClock
      : vanillaDone != null && vanillaDone > 0
        ? vanillaDone
        : total;
  const phases = asArray<Record<string, unknown>>(p.phases).map((ph) => ({
    id: str(ph.id, str(ph.label)),
    label: str(ph.label, humanId(str(ph.id))),
    sec: sanePhaseSec(ph.sec, phaseBudget),
  }));
  const slowest = asArray<Record<string, unknown>>(p.slowest).map((s) => ({
    phase: str(s.phase),
    sec: sanePhaseSec(s.sec, phaseBudget),
  }));
  const warnings = expandWarnings(p.warnings);
  const errors = asArray<Record<string, unknown>>(p.errors).map(normalizeError);
  const warning_event_count = Math.max(
    num(p.warning_event_count, 0),
    warnings.length,
  );
  const cmp = asRecord(p.compare_to_last_boot);
  const compare =
    Object.keys(cmp).length === 0
      ? null
      : {
          direction: str(cmp.direction, 'same'),
          delta_sec: cmp.delta_sec == null ? null : num(cmp.delta_sec),
        };

  let boot_history = asArray<Record<string, unknown>>(p.boot_history)
    .map((h) => {
      const total = num(h.total_sec, NaN);
      if (!Number.isFinite(total) || total < 0) return null;
      const phases = asArray<Record<string, unknown>>(h.phases)
        .map((ph) => {
          const sec = num(ph.sec, NaN);
          if (!Number.isFinite(sec) || sec < 0) return null;
          const id = str(ph.id, str(ph.label, 'phase'));
          return {
            id,
            label: str(ph.label, humanId(id)),
            sec: Math.round(sec * 10) / 10,
          };
        })
        .filter((ph): ph is BootHistoryPhase => ph != null);
      return {
        done_at: h.done_at == null ? null : str(h.done_at),
        total_sec: Math.round(total * 10) / 10,
        status: str(h.status, 'unknown'),
        phases,
      };
    })
    .filter((h): h is BootHistoryEntry => h != null);

  // Fallback: previous + current from compare when history is missing.
  if (boot_history.length === 0 && total != null) {
    const currentPhases = phases
      .filter((ph) => ph.sec != null)
      .map((ph) => ({ id: ph.id, label: ph.label, sec: ph.sec as number }));
    const rows: BootHistoryEntry[] = [];
    if (compare?.delta_sec != null && Number.isFinite(compare.delta_sec)) {
      const prev = Math.round((total - compare.delta_sec) * 10) / 10;
      if (Number.isFinite(prev) && prev >= 0) {
        rows.push({ done_at: null, total_sec: prev, status: 'unknown', phases: [] });
      }
    }
    rows.push({
      done_at: p.done_at == null ? null : str(p.done_at),
      total_sec: total,
      status: str(p.status, 'unknown'),
      phases: currentPhases,
    });
    boot_history = rows;
  } else if (boot_history.length > 0) {
    // Ensure latest entry has current phases when history lacked them.
    const last = boot_history[boot_history.length - 1]!;
    if ((!last.phases || last.phases.length === 0) && phases.some((ph) => ph.sec != null)) {
      last.phases = phases
        .filter((ph) => ph.sec != null)
        .map((ph) => ({ id: ph.id, label: ph.label, sec: ph.sec as number }));
    }
  }

  return {
    total_sec: total,
    vanilla_done_sec: vanillaDone,
    wall_clock_sec: wallClock,
    modernfix_sec: modernFix,
    total_source: totalSource,
    done_at: p.done_at == null ? null : str(p.done_at),
    status: str(p.status, 'unknown'),
    phases,
    slowest,
    warnings,
    warning_event_count,
    errors,
    compare,
    boot_history,
  };
}
