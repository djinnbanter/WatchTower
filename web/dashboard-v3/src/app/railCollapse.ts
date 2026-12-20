export const COLLAPSE_KEY = 'wt.rail.collapsed';

type Reader = Pick<Storage, 'getItem'> | null | undefined;
type Writer = Pick<Storage, 'setItem'> | null | undefined;

/** True only for the string "1". A missing key, junk or a storage that throws all read as expanded. */
export function readCollapsed(storage: Reader): boolean {
  try {
    return storage?.getItem(COLLAPSE_KEY) === '1';
  } catch {
    return false;
  }
}

export function writeCollapsed(storage: Writer, value: boolean): void {
  try {
    storage?.setItem(COLLAPSE_KEY, value ? '1' : '0');
  } catch {
    // Private mode or a full disk: the rail still collapses for this visit.
  }
}

/** Flips the state, saves it and returns the new value. */
export function toggleCollapsed(storage: Writer, current: boolean): boolean {
  const next = !current;
  writeCollapsed(storage, next);
  return next;
}
