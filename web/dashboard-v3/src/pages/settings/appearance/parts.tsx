import type { ReactNode } from 'react';
import {
  ACCENT_CHOICES,
  DENSITY_CHOICES,
  FONT_CHOICES,
  MOTION_CHOICES,
  SPACING_CHOICES,
  THEME_CHOICES,
  type AccentChoice,
  type DensityChoice,
  type FontChoice,
  type MotionChoice,
  type SpacingChoice,
  type ThemeChoice,
} from '../../../app/appearance';
import { Chip } from '../../../kit/Chip';
import { Segmented } from '../../../kit/Segmented';
import type { ZoneMode } from '../accountView';
import { choiceSub, type LookChoices } from './rowsView';
import './appearance-rows.css';

export type LookChange = Partial<LookChoices>;

/** Everything the rows need to draw the Appearance settings. The panel owns the state and the saving. */
export type AppearanceUi = LookChoices & {
  mode: ZoneMode;
  zoneModes: ReadonlyArray<{ id: ZoneMode; label: string }>;
  shownZone: string;
  zones: readonly string[];
  /** "Europe/London, where it is 10:32 now" */
  showing: string;
  choose: (change: LookChange) => void;
  chooseMode: (mode: ZoneMode) => void;
  choosePick: (zone: string) => void;
};

/** One setting: name and help on the left, the control on the right, the sample (if any) under the control. */
export function SettingRow({ id, label, help, control, sample, htmlFor }: { id: string; label: string; help: ReactNode; control: ReactNode; sample?: ReactNode; htmlFor?: string }) {
  return (
    <div className="apd-row">
      <div className="apd-row-text">
        {htmlFor ? (
          <label id={id} htmlFor={htmlFor} className="ac-row-label">
            {label}
          </label>
        ) : (
          <p id={id} className="ac-row-label">
            {label}
          </p>
        )}
        <p className="ac-row-help">{help}</p>
      </div>
      <div className="apd-row-control">{control}</div>
      {sample ? <div className="apd-row-sample">{sample}</div> : null}
    </div>
  );
}

export function ThemePicker({ ui, labelledBy }: { ui: AppearanceUi; labelledBy: string }) {
  return (
    <div className="ac-themes apd-themes" role="group" aria-labelledby={labelledBy}>
      {THEME_CHOICES.map((t) => {
        const ink = t.id === 'light' ? 16 : 14;
        return (
          <button key={t.id} type="button" className="ac-theme" aria-pressed={ui.theme === t.id} onClick={() => ui.choose({ theme: t.id as ThemeChoice })}>
            <span className="ac-prev" aria-hidden="true" style={{ background: t.previewBg }}>
              <span className="ac-prev-card" style={{ background: t.previewCard, borderColor: `color-mix(in srgb, ${t.previewInk} ${ink}%, transparent)` }} />
              <span className="ac-prev-line" style={{ background: t.previewInk }} />
              <span className="ac-prev-dot" />
            </span>
            <span className="ac-theme-name">{t.label}</span>
            <span className="ac-theme-sub">{t.sub}</span>
          </button>
        );
      })}
    </div>
  );
}

export function AccentPicker({ ui, labelledBy }: { ui: AppearanceUi; labelledBy: string }) {
  return (
    <div className="ac-chips" role="group" aria-labelledby={labelledBy}>
      {ACCENT_CHOICES.map((a) => (
        <Chip key={a.id} variant="choice" selected={ui.accent === a.id} onClick={() => ui.choose({ accent: a.id as AccentChoice })}>
          <span className="ac-swatch" aria-hidden="true" style={{ background: a.hex }} />
          {a.label}
        </Chip>
      ))}
    </div>
  );
}

/** Font cards, each with a line set in its own font. */
export function FontPicker({ ui, labelledBy }: { ui: AppearanceUi; labelledBy: string }) {
  return (
    <div className="ac-fonts" role="group" aria-labelledby={labelledBy}>
      {FONT_CHOICES.map((f) => (
        <button key={f.id} type="button" className="ac-font" aria-pressed={ui.font === f.id} onClick={() => ui.choose({ font: f.id as FontChoice })}>
          <span className="ac-theme-name">{f.label}</span>
          <span className="ac-theme-sub">{f.sub}</span>
          <span className="ac-font-sample" lang="en" data-font-sample={f.id}>
            {f.sample}
          </span>
        </button>
      ))}
    </div>
  );
}

export function SpacingControl({ ui }: { ui: AppearanceUi }) {
  return <Segmented label="Line spacing" items={SPACING_CHOICES.map((c) => ({ id: c.id, label: c.label }))} value={ui.spacing} onChange={(id) => ui.choose({ spacing: id as SpacingChoice })} />;
}

export function MotionControl({ ui }: { ui: AppearanceUi }) {
  return <Segmented label="Motion" items={MOTION_CHOICES.map((c) => ({ id: c.id, label: c.label }))} value={ui.motion} onChange={(id) => ui.choose({ motion: id as MotionChoice })} />;
}

export function DensityControl({ ui }: { ui: AppearanceUi }) {
  return <Segmented label="Row height" items={DENSITY_CHOICES.map((c) => ({ id: c.id, label: c.label }))} value={ui.density} onChange={(id) => ui.choose({ density: id as DensityChoice })} />;
}

export function ZoneModeControl({ ui }: { ui: AppearanceUi }) {
  return <Segmented label="Time zone" items={ui.zoneModes.map((z) => ({ id: z.id, label: z.label }))} value={ui.mode} onChange={(id) => ui.chooseMode(id as ZoneMode)} />;
}

export function ZoneSelect({ ui, id }: { ui: AppearanceUi; id: string }) {
  return (
    <select id={id} className="ac-select" value={ui.shownZone} disabled={ui.mode !== 'zone'} onChange={(e) => ui.choosePick(e.target.value)}>
      {ui.zones.map((z) => (
        <option key={z} value={z}>
          {z}
        </option>
      ))}
    </select>
  );
}

const SAMPLE_TEXT = 'Server healthy, 12 players online, last backup 2 hours ago, no crash reports waiting for review.';

export function SpacingSample({ ui }: { ui: AppearanceUi }) {
  return (
    <p className="ac-display-sample" data-spacing-sample={ui.spacing} lang="en">
      {choiceSub(SPACING_CHOICES, ui.spacing)}. {SAMPLE_TEXT}
    </p>
  );
}

export function MotionSample({ ui }: { ui: AppearanceUi }) {
  return (
    <p className="ac-display-sample ac-motion-sample" data-motion-sample={ui.motion}>
      <span className="ac-motion-bar" aria-hidden="true" />
      {choiceSub(MOTION_CHOICES, ui.motion)}.
    </p>
  );
}

export function DensityRows({ density }: { density: DensityChoice }) {
  return (
    <ul className="ac-display-sample ac-density-sample" data-density-sample={density} aria-label="Sample rows">
      <li>
        Create 6.0.10<span>19 mods need it</span>
      </li>
      <li>
        Sodium 0.6.5<span>Up to date</span>
      </li>
      <li>
        Lithium 0.14.3<span>Up to date</span>
      </li>
    </ul>
  );
}
