import { ExternalLink } from 'lucide-react';
import { modLinkEntries } from '@/features/mods/mod-links';

export function DeskModLinks({
  mod,
  layout = 'stack',
}: {
  mod: Record<string, unknown>;
  layout?: 'inline' | 'stack';
}) {
  const chips = modLinkEntries(mod);
  if (!chips.length) return null;

  return (
    <div
      className={
        layout === 'stack'
          ? 'flex flex-col gap-1.5'
          : 'flex flex-wrap items-center gap-1.5'
      }
      onClick={(e) => e.stopPropagation()}
    >
      {chips.map(({ href, label }) => (
        <a
          key={label}
          href={href}
          target="_blank"
          rel="noopener noreferrer"
          className="inline-flex items-center gap-1.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-2.5 py-1.5 font-mono text-xs text-primary hover:border-primary/40 hover:text-foreground"
          title={label === 'Modrinth' || label.startsWith('Open') ? 'Opens Modrinth in a new tab' : 'Opens in a new tab'}
        >
          {label}
          <ExternalLink size={11} />
        </a>
      ))}
    </div>
  );
}
