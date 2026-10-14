export type PackChangeKind = 'added' | 'removed' | 'changed';

export function packChangesLead(added: number, removed: number, changed: number): string {
  const parts: string[] = [];
  if (added > 0) parts.push(added === 1 ? '1 jar added' : `${added} jars added`);
  if (removed > 0) parts.push(removed === 1 ? '1 gone' : `${removed} gone`);
  if (changed > 0) parts.push(changed === 1 ? '1 swapped' : `${changed} swapped`);
  if (!parts.length) return 'No jar changes since last boot.';
  if (parts.length === 1) return `${parts[0]} since last boot.`;
  const last = parts.pop() as string;
  return `${parts.join(', ')}, ${last} since last boot.`;
}

export function formatJarBytes(n: number | null | undefined): string | null {
  if (n == null || !Number.isFinite(n) || n < 0) return null;
  if (n < 1024) return `${Math.round(n)} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(n < 10 * 1024 ? 1 : 0)} KB`;
  return `${(n / (1024 * 1024)).toFixed(1)} MB`;
}

export function changeVersionLine(item: Record<string, unknown>): string {
  const prev = String(item.prev_version || item.old_version || item.previous_version || '').trim();
  const next = String(item.version || item.new_version || '').trim();
  if (prev && next && prev !== next) return `${prev} → ${next}`;
  return next || prev;
}

export function changeJarLine(item: Record<string, unknown>): string {
  const jar = String(item.jar || '').trim();
  const prevJar = String(item.prev_jar || '').trim();
  if (prevJar && jar && prevJar !== jar) return `${prevJar} → ${jar}`;
  return jar || prevJar;
}

export function changeRowId(item: Record<string, unknown>): string {
  return String(item.mod_id || item.id || '').trim();
}

export function changeRowName(item: Record<string, unknown>): string {
  const id = changeRowId(item);
  return String(item.display_name || item.name || id || '—').trim() || '—';
}

export const CHANGE_GROUP_ORDER: PackChangeKind[] = ['removed', 'added', 'changed'];
