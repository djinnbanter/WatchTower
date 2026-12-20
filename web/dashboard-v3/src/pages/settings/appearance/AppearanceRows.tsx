// The Appearance settings: every setting is one full-width row, grouped in three panels.
import {
  AccentPicker,
  DensityControl,
  DensityRows,
  FontPicker,
  MotionControl,
  MotionSample,
  SettingRow,
  SpacingControl,
  SpacingSample,
  ThemePicker,
  ZoneModeControl,
  ZoneSelect,
  type AppearanceUi,
} from './parts';
import { GROUPS, HELP, READING_NOTE, zoneHelp } from './rowsView';

export function AppearanceRows({ ui }: { ui: AppearanceUi }) {
  return (
    <>
      <section className="k-panel apd-panel" aria-labelledby="apd-look">
        <h3 id="apd-look" className="ac-h apd-head">
          {GROUPS.look}
        </h3>
        <SettingRow id="apd-theme" label="Theme" help={HELP.theme} control={<ThemePicker ui={ui} labelledBy="apd-theme" />} />
        <SettingRow id="apd-accent" label="Accent colour" help={HELP.accent} control={<AccentPicker ui={ui} labelledBy="apd-accent" />} />
        <SettingRow id="apd-font" label="Font" help={HELP.font} control={<FontPicker ui={ui} labelledBy="apd-font" />} />
      </section>

      <section className="k-panel apd-panel" aria-labelledby="apd-read">
        <div className="apd-head">
          <h3 id="apd-read" className="ac-h">
            {GROUPS.reading}
          </h3>
          <p className="ac-row-help">{READING_NOTE}</p>
        </div>
        <SettingRow id="apd-spacing" label="Line spacing" help={HELP.spacing} control={<SpacingControl ui={ui} />} sample={<SpacingSample ui={ui} />} />
        <SettingRow id="apd-motion" label="Motion" help={HELP.motion} control={<MotionControl ui={ui} />} sample={<MotionSample ui={ui} />} />
        <SettingRow id="apd-density" label="Row height" help={HELP.density} control={<DensityControl ui={ui} />} sample={<DensityRows density={ui.density} />} />
      </section>

      <section className="k-panel apd-panel" aria-labelledby="apd-time">
        <h3 id="apd-time" className="ac-h apd-head">
          {GROUPS.time}
        </h3>
        <SettingRow id="apd-tz" label="Time zone" help={HELP.zoneMode} control={<ZoneModeControl ui={ui} />} />
        <SettingRow id="apd-zone" htmlFor="tz-sel" label="Zone" help={zoneHelp(ui.showing)} control={<ZoneSelect ui={ui} id="tz-sel" />} />
      </section>
    </>
  );
}
