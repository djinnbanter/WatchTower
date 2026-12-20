/** Set by vite.config.ts from gradle.properties `mod_version` at build time. Absent in tests and when the file cannot be read. */
declare const __WT_VERSION__: string | undefined;

/** The version string as printed, or undefined when there is nothing real to print. */
export function formatBuildVersion(raw: string | undefined): string | undefined {
  const v = raw?.trim();
  return v ? v : undefined;
}

/** Reads `mod_version=...` from gradle.properties text. Comment lines (# or !) are ignored. */
export function parseModVersion(text: string): string | undefined {
  for (const line of text.split(/\r?\n/)) {
    const t = line.trim();
    if (!t || t.startsWith('#') || t.startsWith('!')) continue;
    const m = t.match(/^mod_version\s*[=:]\s*(.*)$/);
    if (m) return formatBuildVersion(m[1]);
  }
  return undefined;
}

export function buildVersion(): string | undefined {
  return formatBuildVersion(typeof __WT_VERSION__ === 'undefined' ? undefined : __WT_VERSION__);
}
