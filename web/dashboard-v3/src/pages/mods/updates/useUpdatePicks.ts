import { useMemo, useState } from 'react';
import {
  autoIncludeReasons,
  clearPicks,
  isLibraryForTogether,
  isTogetherPairReady,
  isUpdateBlocked,
  isUpdateTicked,
  pickAllSafe,
  requiredLibrariesFor,
} from '../updatesView';
import type { ModUpdatePlan } from '../modsTypes';
import type { ModCapabilities, ModUpdateCard } from '../view';

/** Ticks for the Updates list: which rows are ticked, which are locked, and what the bulk button sends. */
export type UpdatePicks = {
  allowNonSafe: boolean;
  setAllowNonSafe: (v: boolean) => void;
  isTicked: (u: ModUpdateCard) => boolean;
  /** Not marked Safe while the "also let me pick" box is clear. */
  isLocked: (u: ModUpdateCard) => boolean;
  canTick: (u: ModUpdateCard) => boolean;
  toggle: (u: ModUpdateCard) => void;
  toggleGroup: (members: readonly ModUpdateCard[]) => void;
  selected: ModUpdateCard[];
  autoReasons: Map<string, string>;
  selectAllSafe: () => void;
  clear: () => void;
};

export function useUpdatePicks(
  updates: ModUpdateCard[],
  caps: ModCapabilities,
  busy: boolean,
  updatePlan?: ModUpdatePlan | null,
): UpdatePicks {
  const [picked, setPicked] = useState<Record<string, boolean>>({});
  const [allowNonSafe, setAllowNonSafe] = useState(false);

  const selected = useMemo(
    () => updates.filter((u) => isUpdateTicked(u, picked, allowNonSafe, updates, updatePlan)),
    [updates, picked, allowNonSafe, updatePlan],
  );
  const autoReasons = useMemo(() => autoIncludeReasons(selected), [selected]);

  const isTicked = (u: ModUpdateCard) => isUpdateTicked(u, picked, allowNonSafe, updates, updatePlan);
  const isLocked = (u: ModUpdateCard) => {
    if (isUpdateBlocked(u, updatePlan)) return true;
    if (u.band === 'safe' || allowNonSafe) return false;
    if (updatePlan) {
      const gid = u.planGroupId || updatePlan.mod_to_group?.[u.modId.toLowerCase()];
      const grp = gid ? updatePlan.groups.find((g) => g.id === gid) : undefined;
      if (grp && grp.status === 'ready' && grp.steps.length > 1) return false;
    }
    if (isTogetherPairReady(u, updates)) return false;
    if (isLibraryForTogether(u, updates) && Boolean(u.versionId) && u.blockers.length === 0) return false;
    return true;
  };
  return {
    allowNonSafe,
    setAllowNonSafe,
    isTicked,
    isLocked,
    canTick: (u) => !isLocked(u) && Boolean(u.versionId) && caps.canMutate && !busy,
    toggle: (u) =>
      setPicked((prev) => {
        if (isUpdateBlocked(u, updatePlan)) return prev;
        const currentlyOn = isUpdateTicked(u, prev, allowNonSafe, updates, updatePlan);
        const nextOn = !currentlyOn;
        const next: Record<string, boolean> = { ...prev, [u.modId]: nextOn };
        if (nextOn) {
          for (const lib of requiredLibrariesFor(u, updates)) {
            if (lib.versionId && lib.blockers.length === 0 && !isUpdateBlocked(lib, updatePlan)) {
              next[lib.modId] = true;
            }
          }
        } else {
          // Unticking a required library also unticks any selected together-mod that needs it.
          const libKey = u.modId.toLowerCase();
          for (const other of updates) {
            if (other.coUpdates.some((c) => c.reason === 'needed_by_new_version' && c.modId.toLowerCase() === libKey)) {
              next[other.modId] = false;
            }
          }
        }
        return next;
      }),
    toggleGroup: (members) =>
      setPicked((prev) => {
        if (members.some((m) => isUpdateBlocked(m, updatePlan))) return prev;
        const allOn = members.every((m) => isUpdateTicked(m, prev, allowNonSafe, updates, updatePlan));
        const nextOn = !allOn;
        const next: Record<string, boolean> = { ...prev };
        for (const m of members) {
          next[m.modId] = nextOn;
        }
        return next;
      }),
    selected,
    autoReasons,
    selectAllSafe: () => setPicked(pickAllSafe(updates, updatePlan)),
    clear: () => setPicked(clearPicks(updates)),
  };
}
