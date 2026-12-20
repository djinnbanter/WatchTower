/**
 * "Pending restart": the server lists the new jar file names it changed since the last boot
 * (`needs_restart_detail.jars`). A row is pending when its jar is one of them.
 */
function baseName(jar: string): string {
  return jar.trim().replace(/\\/g, '/').split('/').pop()!.toLowerCase();
}

export function isPendingRestart(jar: string | undefined | null, restartJars: readonly string[]): boolean {
  if (!jar || restartJars.length === 0) return false;
  const key = baseName(jar);
  if (!key) return false;
  return restartJars.some((j) => baseName(j) === key);
}

/** Mod ids behind the pending jars: the backup that swapped the jar in, or the installed mod with that file. */
export function pendingRestartModIds(
  restartJars: readonly string[],
  backups: ReadonlyArray<{ modId: string; swappedInBasename?: string }>,
  mods: ReadonlyArray<{ id: string; jarFile: string; jarRaw?: string }>,
): Set<string> {
  const ids = new Set<string>();
  for (const b of backups) {
    if (b.modId && isPendingRestart(b.swappedInBasename, restartJars)) ids.add(b.modId);
  }
  for (const m of mods) {
    if (isPendingRestart(m.jarFile, restartJars) || isPendingRestart(m.jarRaw, restartJars)) ids.add(m.id);
  }
  return ids;
}

/** An update row is pending when its jar or its mod is behind a changed jar. */
export function isPendingUpdate(
  card: { modId: string; jarFile?: string },
  restartJars: readonly string[],
  restartModIds?: ReadonlySet<string>,
): boolean {
  return isPendingRestart(card.jarFile, restartJars) || Boolean(restartModIds?.has(card.modId));
}
