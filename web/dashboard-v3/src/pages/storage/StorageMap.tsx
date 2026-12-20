import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { KeyboardEvent } from 'react';
import type { StorageNode } from '../insights/storageTree';
import {
  KIND_LABEL,
  groupSmall,
  keyAction,
  kindsIn,
  layoutMap,
  mapHeight,
  moveTile,
  tileAria,
  tileColor,
  tileFacts,
  tooltipPos,
  type MapTile,
  type StorageKind,
} from './mapModel';

type Props = {
  /** The folder the map is showing. Its children are the tiles. */
  active: StorageNode;
  depth: number;
  selectedId: string | null;
  onSelect: (id: string) => void;
  onEnter: (id: string) => void;
  /** Goes up by one each time the folder changes, so focus can move onto the new tiles. */
  focusTick: number;
  /** The tile to focus then (the folder just left when going up). */
  focusHint?: string | null;
};

/** Legend swatch colour: the kind at a middle shade, the same mix the tiles use. */
export function KindSwatch({ kind }: { kind: StorageKind }) {
  return <i className="st-swatch" style={{ background: tileColor(kind, 52) }} aria-hidden="true" />;
}

export function StorageMap({ active, depth, selectedId, onSelect, onEnter, focusTick, focusHint }: Props) {
  const hostRef = useRef<HTMLDivElement>(null);
  const tileRefs = useRef(new Map<string, HTMLButtonElement>());
  const [width, setWidth] = useState(640);
  const [hoverId, setHoverId] = useState<string | null>(null);
  const [focusId, setFocusId] = useState<string | null>(null);
  const seenTick = useRef(focusTick);

  useEffect(() => {
    const el = hostRef.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver((entries) => {
      for (const entry of entries) {
        const w = Math.round(entry.contentRect.width);
        if (w > 40) setWidth(w);
      }
    });
    ro.observe(el);
    if (el.clientWidth > 40) setWidth(el.clientWidth);
    return () => ro.disconnect();
  }, []);

  const height = mapHeight(width);
  const tiles = useMemo(() => {
    const nodes = active.children?.length ? groupSmall(active) : [active];
    return layoutMap(nodes, width, height);
  }, [active, width, height]);

  const kinds = useMemo(() => kindsIn(tiles), [tiles]);
  const rovingId = tiles.some((t) => t.id === selectedId) ? selectedId : (tiles[0]?.id ?? null);
  const shownId = hoverId ?? focusId;
  const shown = shownId ? tiles.find((t) => t.id === shownId) : undefined;

  // After going into or out of a folder the old tiles are gone, so put focus on the new roving tile.
  useLayoutEffect(() => {
    if (seenTick.current === focusTick) return;
    seenTick.current = focusTick;
    const id = focusHint && tiles.some((t) => t.id === focusHint) ? focusHint : tiles[0]?.id;
    if (id) tileRefs.current.get(id)?.focus();
  }, [focusTick, focusHint, tiles]);

  const focusTile = (id: string | null) => {
    if (!id) return;
    onSelect(id);
    tileRefs.current.get(id)?.focus();
  };

  const onKeyDown = (e: KeyboardEvent<HTMLButtonElement>, tile: MapTile) => {
    const action = keyAction(e.key, { canEnter: tile.canEnter, depth });
    if (!action) return;
    if (action.kind === 'move') {
      e.preventDefault();
      focusTile(moveTile(tiles, tile.id, action.key));
    } else if (action.kind === 'into') {
      e.preventDefault();
      onEnter(tile.id);
    } else if (action.kind === 'select') {
      e.preventDefault();
      onSelect(tile.id);
    }
    // Escape is handled by the section around the map and the details, so it also works from the buttons there.
  };

  const tip = shown ? tileFacts(shown) : null;
  const pos = shown ? tooltipPos(shown, width, height) : null;

  return (
    <div className="st-map-col">
      <ul className="st-legend" aria-label="Colours by kind">
        {kinds.map((k) => (
          <li key={k}>
            <KindSwatch kind={k} />
            {KIND_LABEL[k]}
          </li>
        ))}
        <li className="st-legend-note">Darker means bigger within a kind</li>
      </ul>

      <div ref={hostRef} className="st-map-host">
        <div className="st-map" style={{ height }} role="group" aria-label="Space map">
          {tiles.map((tile) => {
            const on = tile.id === selectedId;
            return (
              <div
                key={tile.id}
                className="st-tile-slot"
                style={{ left: tile.x, top: tile.y, width: tile.w, height: tile.h }}
              >
                <button
                  type="button"
                  ref={(el) => {
                    if (el) tileRefs.current.set(tile.id, el);
                    else tileRefs.current.delete(tile.id);
                  }}
                  className={`st-tile${on ? ' st-tile-on' : ''}${tile.canEnter ? ' st-tile-dir' : ''}`}
                  style={{ background: tileColor(tile.kind, tile.shade) }}
                  tabIndex={tile.id === rovingId ? 0 : -1}
                  aria-label={tileAria(tile)}
                  aria-pressed={on}
                  onClick={() => onSelect(tile.id)}
                  onDoubleClick={() => {
                    if (tile.canEnter) onEnter(tile.id);
                  }}
                  onKeyDown={(e) => onKeyDown(e, tile)}
                  onMouseEnter={() => setHoverId(tile.id)}
                  onMouseLeave={() => setHoverId((cur) => (cur === tile.id ? null : cur))}
                  onFocus={() => setFocusId(tile.id)}
                  onBlur={() => setFocusId((cur) => (cur === tile.id ? null : cur))}
                >
                  {tile.label !== 'none' ? <span className="st-tile-name">{tile.node.label}</span> : null}
                  {tile.label === 'full' ? (
                    <span className="st-tile-size">{`${tileFacts(tile).size} · ${tile.sharePct.toFixed(0)}%`}</span>
                  ) : null}
                </button>
              </div>
            );
          })}
          {tip && pos ? (
            <div className="st-tip" role="presentation" style={{ left: pos.left, top: pos.top }}>
              <strong>{tip.name}</strong>
              <span>{`${tip.size}, ${tip.share}`}</span>
              {tip.files ? <span>{tip.files}</span> : null}
              {tip.hint ? <span className="st-tip-hint">{tip.hint}</span> : null}
            </div>
          ) : null}
        </div>
      </div>
      <p className="in-note-line">
        Each box is sized by the space it uses. Arrow keys move between boxes, Enter goes in, Escape comes back out.
        The Folders view lists the same space as rows.
      </p>
    </div>
  );
}
