import type { SettingsPanelId } from '../../app/pages';

/** Hand types for the Settings view-model. Server shapes come from wire.gen.ts. */

/** A Settings section: every panel id plus the Your account section the board draws (DeskSettings `account`). */
export type SectionId = SettingsPanelId | 'account';

export type FormPanel = 'general' | 'monitoring' | 'backups' | 'alerts' | 'integrations';

export type FieldSpec = {
  /** The snake_case key GET /api/settings sends (SettingsRoutes.java:558-659). */
  key: string;
  label: string;
  help?: string;
  kind: 'switch' | 'number' | 'select' | 'text';
  unit?: string;
  /** Java clamps to ConfKeys min and max (ConfKeys.java); the form refuses outside them instead. */
  min?: number;
  max?: number;
  /** A decimal number (TPS, tick time, disk write time). Others are whole numbers. */
  decimal?: boolean;
  options?: { value: string; label: string }[];
  /** Internet use keys: only the owner may change them (OutboundSettings.java:46-49). */
  ownerOnly?: boolean;
  /** Shown but never saved from the form. */
  readOnly?: boolean;
  /** The switch that must be on before this field can be edited. */
  needs?: string;
  panel: FormPanel;
  /** The card title inside the section. */
  group: string;
};

export type SettingsForm = Record<string, unknown>;

export type Tile = { id: string; title: string; lead: string; keys: string[] };
export type TileGroup = { name: string; tiles: Tile[] };

export type Validation = { ok: true; value: number } | { ok: false; error: string };

export type InternetRow = {
  /** The conf key POST /api/settings `internetUse` takes. */
  key: string;
  label: string;
  on: boolean;
  /** Other calls that share this key, so one switch covers them all. */
  alsoFor: string[];
  sends: string;
  hostText: string;
};

export type InternetView =
  | { kind: 'owner_only'; text: string }
  | { kind: 'loading' }
  | { kind: 'failed' }
  | { kind: 'list'; rows: InternetRow[]; summary: string; offCopy: string };

export type StorageSection = {
  engine: 'sqlite' | 'json';
  engineLabel: string;
  problem: boolean;
  pendingLine: string | null;
  recoveryLine: string | null;
  canChange: boolean;
  /** Why the switch button is off, or null when it can be used. */
  switchBlocked: string | null;
  switchTo: 'sqlite' | 'json';
  switchLabel: string;
  canCancel: boolean;
  detail: { locked: boolean; choices: { hours: number; label: string; active: boolean; pending: boolean }[] };
  lastMove: string | null;
};

export type PanelAccess = 'open' | 'owner_only' | 'admin_only';
