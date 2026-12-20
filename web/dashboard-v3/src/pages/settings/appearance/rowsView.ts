// Words and pure helpers for the Appearance rows. No DOM, no React.
import type { AccentChoice, DensityChoice, FontChoice, MotionChoice, SpacingChoice, ThemeChoice } from '../../../app/appearance';

export type LookChoices = {
  theme: ThemeChoice;
  accent: AccentChoice;
  font: FontChoice;
  spacing: SpacingChoice;
  motion: MotionChoice;
  density: DensityChoice;
};

/** The three panels, top to bottom. */
export const GROUPS = {
  look: 'Colours and font',
  reading: 'Reading and motion',
  time: 'Times',
} as const;

/** The note under the Reading and motion heading. */
export const READING_NOTE = 'Saved with your account, like the font. Each change shows at once.';

/** Help line under each setting's name. */
export const HELP = {
  theme: 'The colours of every page.',
  accent: 'Used for buttons, links and the selected tab. Status colours stay the same, whatever you pick.',
  font: 'Changes the text across the dashboard. The WatchTower name at the top stays as it is.',
  spacing: 'Space between lines of text.',
  motion: 'Whether things on screen move when they change.',
  density: 'How tall rows are in lists and tables.',
  zoneMode: 'Which zone the dashboard shows times in.',
} as const;

/** Help line of the Zone row. `showing` is "Europe/London, where it is 10:32 now". */
export function zoneHelp(showing: string): string {
  return `Used when Time zone is set to Pick one. Showing times in ${showing}.`;
}

/** The sub line of a display choice ("More air between lines, easier to read"). */
export function choiceSub(rows: ReadonlyArray<{ id: string; sub: string }>, id: string): string {
  return rows.find((r) => r.id === id)?.sub ?? '';
}
