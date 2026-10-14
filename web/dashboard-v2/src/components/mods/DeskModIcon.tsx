import { useEffect, useState } from 'react';
import { cn } from '@/lib/utils';
import { modIconSources, modLetter } from '@/features/mods/mod-icon';

export function DeskModIcon({
  mod,
  name,
  size = 36,
  className,
}: {
  mod?: Record<string, unknown> | null;
  name: string;
  size?: number;
  className?: string;
}) {
  const sources = modIconSources(mod ?? null);
  const sourceKey = sources.join('|');
  const [failed, setFailed] = useState(0);
  useEffect(() => setFailed(0), [sourceKey]);
  const url = sources[failed];
  const dim = { width: size, height: size };

  if (!url) {
    return (
      <span
        className={cn(
          'inline-flex shrink-0 items-center justify-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] font-mono font-bold text-primary',
          className,
        )}
        style={dim}
        aria-hidden
      >
        {modLetter(name)}
      </span>
    );
  }

  return (
    <img
      key={url}
      className={cn('shrink-0 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] object-contain', className)}
      src={url}
      alt=""
      width={size}
      height={size}
      style={dim}
      loading="lazy"
      referrerPolicy="no-referrer"
      onError={() => setFailed((n) => n + 1)}
    />
  );
}
