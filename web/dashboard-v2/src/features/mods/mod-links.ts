export type ModLinkEntry = { label: string; href: string };

export function modLinkEntries(mod: Record<string, unknown> | null | undefined): ModLinkEntry[] {
  if (!mod) return [];
  return (
    [
      [mod.modrinth_compatible_url || mod.modrinth_cta_url || mod.modrinth_url, 'Modrinth'],
      [mod.modrinth_wiki_url, 'Wiki'],
      [mod.modrinth_source_url, 'Source'],
      [mod.modrinth_issues_url, 'Issues'],
      [mod.modrinth_discord_url, 'Discord'],
    ] as [unknown, string][]
  )
    .filter(([href]) => !!href)
    .map(([href, label]) => ({ href: String(href), label }));
}
