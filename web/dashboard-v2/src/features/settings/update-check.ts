export type UpdateCheckView = {
  enabled: boolean;
  current: string;
  latest: string | null;
  available: boolean;
  error: string | null;
  modrinthUrl: string | null;
};

function str(v: unknown): string {
  return typeof v === 'string' && v.trim() ? v.trim() : '';
}

export function parseUpdateCheck(raw: Record<string, unknown> | null | undefined): UpdateCheckView {
  const r = raw ?? {};
  const current = str(r.current) || str(r.current_version) || 'unknown';
  const urls = r.urls && typeof r.urls === 'object' && !Array.isArray(r.urls)
    ? (r.urls as Record<string, unknown>)
    : {};
  const modrinthUrl = str(r.modrinth_url) || str(urls.modrinth) || null;
  const error = str(r.error) || null;
  return {
    enabled: r.enabled !== false,
    current,
    latest: str(r.latest_version) || null,
    available: r.update_available === true,
    error,
    modrinthUrl,
  };
}

export function updateCheckSentence(v: UpdateCheckView): string {
  if (!v.enabled) return 'Update check is off in Settings.';
  if (v.error) return 'Could not reach GitHub/Modrinth. Offline is allowed.';
  if (v.available) return 'A newer build is on Modrinth.';
  return `This install matches the latest check: ${v.current}.`;
}
