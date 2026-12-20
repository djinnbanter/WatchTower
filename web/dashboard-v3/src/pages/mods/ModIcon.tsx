import { useState } from 'react';
import { iconLetter, iconSources, pickIconSource } from './icon';

/**
 * Mod icon: Modrinth first, then the jar's own icon, then a letter tile.
 * The tile sits under the image the whole time, so a slow or failed load never shows a broken frame.
 */
export function ModIcon({
  mod,
  size = 32,
}: {
  mod: { id: string; displayName: string; modrinthIconUrl?: string };
  size?: number;
}) {
  const sources = iconSources(mod);
  const key = sources.join('|');
  const [state, setState] = useState<{ key: string; failed: number; loaded: boolean }>({ key, failed: 0, loaded: false });
  // A different mod in the same slot starts over.
  const cur = state.key === key ? state : { key, failed: 0, loaded: false };
  const src = pickIconSource(sources, cur.failed);
  const style = { width: size, height: size };
  const tile = (
    <span className="md-icon md-icon-fallback" style={style} aria-hidden="true">
      {iconLetter(mod.displayName)}
    </span>
  );
  if (!src) return tile;
  return (
    <span className="md-icon-stack" style={style} aria-hidden="true">
      {!cur.loaded && tile}
      <img
        key={src}
        className={cur.loaded ? 'md-icon' : 'md-icon md-icon-pending'}
        style={style}
        src={src}
        alt=""
        loading="lazy"
        decoding="async"
        width={size}
        height={size}
        onLoad={(e) => {
          // A 0-wide "load" is a failed decode: treat it like an error.
          if (e.currentTarget.naturalWidth === 0) setState({ key, failed: cur.failed + 1, loaded: false });
          else setState({ key, failed: cur.failed, loaded: true });
        }}
        onError={() => setState({ key, failed: cur.failed + 1, loaded: false })}
      />
    </span>
  );
}
