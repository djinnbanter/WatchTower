import { Button } from '../../../kit/Button';
import { Tag } from '../../../kit/Tag';
import { ALLOW_NON_SAFE_LABEL, lockedHint, pickedLine, riskChip } from '../updatesView';
import type { ModUpdatePlan } from '../modsTypes';
import type { ModCapabilities, ModUpdateCard } from '../view';
import type { UpdatePicks } from './useUpdatePicks';

/** What the list gets: the rows in list order, the shared ticks, and the way to a mod's own page. */
export type UpdatesListProps = {
  updates: ModUpdateCard[];
  updatePlan?: ModUpdatePlan | null;
  picks: UpdatePicks;
  onSelectMod: (modId: string) => void;
  /** Jar names and mod ids the server changed since the last boot. */
  restartJars?: readonly string[];
  restartModIds?: ReadonlySet<string>;
};

/** The bar on top of the list: the "also let me pick" box, the count, and the bulk button. The hint sits under it once. */
export function UpdatesBulkBar({
  updates,
  picks,
  caps,
  busy,
  onBatchUpdate,
}: {
  updates: ModUpdateCard[];
  picks: UpdatePicks;
  caps: ModCapabilities;
  busy: boolean;
  onBatchUpdate: (selected: ModUpdateCard[], allowNonSafe: boolean, autoReasons?: ReadonlyMap<string, string>) => void;
}) {
  const n = picks.selected.length;
  const hint = lockedHint(updates, picks.allowNonSafe);
  return (
    <>
      <div className="md-upd-bar">
        <label className="k-toggle">
          <input type="checkbox" checked={picks.allowNonSafe} onChange={() => picks.setAllowNonSafe(!picks.allowNonSafe)} />
          <span>{ALLOW_NON_SAFE_LABEL}</span>
        </label>
        <span className="md-upd-bar-count" aria-live="polite">
          {pickedLine(n, updates.length)}
        </span>
        <span className="md-upd-bar-links">
          <Button kind="ghost" small onClick={picks.selectAllSafe}>
            Select all safe
          </Button>
          <Button kind="ghost" small onClick={picks.clear}>
            Clear
          </Button>
        </span>
        <span className="md-upd-bar-go">
          <Button
            kind="primary"
            disabled={!caps.canMutate || busy || n === 0}
            title={!caps.canMutate ? caps.mutateBlockedTitle : undefined}
            onClick={() => onBatchUpdate(picks.selected, picks.allowNonSafe, picks.autoReasons)}
          >
            {n > 0 ? `Update ${n} ${n === 1 ? 'mod' : 'mods'}` : 'Pick an update'}
          </Button>
        </span>
      </div>
      {hint ? <p className="ud-hint">{hint}</p> : null}
    </>
  );
}

export function UpdateTick({ u, picks }: { u: ModUpdateCard; picks: UpdatePicks }) {
  return (
    <label className="md-cb-wrap" onClick={(e) => e.stopPropagation()}>
      <input
        type="checkbox"
        checked={picks.isTicked(u)}
        disabled={!picks.canTick(u)}
        aria-label={`Include ${u.displayName} ${u.latestCompatible}`}
        onChange={() => picks.toggle(u)}
      />
    </label>
  );
}

/** The verdict, said once: "Safe", or the server's reason ("Needs another mod"). */
export function VerdictTag({ u }: { u: ModUpdateCard }) {
  const chip = riskChip(u.band, u.reasonLabel);
  return <Tag tone={chip.tone}>{chip.label}</Tag>;
}

export function UpdateVersions({ u }: { u: ModUpdateCard }) {
  return (
    <span className="ud-ver">
      {u.currentVersion}
      <span aria-hidden="true"> → </span>
      <span className="sr-only"> to </span>
      {u.latestCompatible}
    </span>
  );
}
