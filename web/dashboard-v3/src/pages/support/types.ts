import type { WireSupportCatalog } from '../../api/wire.gen';

export type SupportCatalog = WireSupportCatalog;

/** The four presets of SupportComposeOptions.Preset that the Desk offers (core/report/support/SupportComposeOptions.java:175-250). */
export type PresetId = 'QUICK' | 'SERVER_TRIAGE' | 'WATCHTOWER_BUG' | 'FULL_EVIDENCE';

/** The four rows of "2. What goes in". */
export type PartId = 'logs' | 'crashes' | 'spark' | 'records';

export type Selection = Record<PartId, boolean>;

/** One row of `POST /api/support/quality-gate` (core/report/SupportQualityGate.java:78-85). */
export type GateCheck = { id: string; status: 'pass' | 'warn' | 'skip'; message: string; required: boolean };

export type GateReply = {
  override_allowed?: boolean;
  summary?: { pass: number; warn: number; skip: number };
  checks?: GateCheck[];
  ok?: boolean;
};

/**
 * `GET /api/reports/status` while a pack builds. The wire shape lacks the stage fields; the jar sends them only
 * while a run is going (http/routes/ReportRoutes.java:378-391). Only the fields this page reads are typed.
 */
export type ComposeStatus = {
  running: boolean;
  success: boolean;
  message: string;
  zip_ready: boolean;
  zip_path?: string;
};

export type Phase = 'idle' | 'checking' | 'warned' | 'building' | 'done';

export type Identity = { loader?: string; port?: string };
