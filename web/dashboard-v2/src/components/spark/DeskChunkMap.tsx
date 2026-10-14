import { useEffect, useState } from 'react';
import { MetaButton } from '@/components/ui/desk';
import { cn } from '@/lib/utils';
import { PanZoomChunkBoard } from '@/features/spark/pan-zoom-chunk-board';
import {
  array,
  busiestHotspotDimension,
  hotspotDimensions,
  mapHotspotsForDimension,
  record,
  text,
  worldDimensionLabel,
  type UnknownRecord,
} from '@/features/spark/model';
import { ChunkInspectFields } from './DeskChunkInspect';
import { DeskSparkFrame } from './DeskSparkFrame';

export function DeskChunkMap({ profile }: { profile: UnknownRecord }) {
  const context = record(profile.context);
  const hotspots = array<UnknownRecord>(context.entity_hotspots);
  const dims = hotspotDimensions(hotspots);
  const [dimension, setDimension] = useState(() => busiestHotspotDimension(hotspots) || dims[0] || '');
  const [selected, setSelected] = useState<UnknownRecord | null>(null);
  const profileKey = text(profile.source_path) || text(profile.source_file) || text(profile.captured_at);

  useEffect(() => {
    const nextDims = hotspotDimensions(hotspots);
    if (dimension && nextDims.includes(dimension)) return;
    setDimension(busiestHotspotDimension(hotspots) || nextDims[0] || '');
  }, [hotspots, dimension]);

  useEffect(() => {
    setSelected(null);
  }, [dimension, profileKey]);

  useEffect(() => {
    if (!selected) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setSelected(null);
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [selected]);

  if (!hotspots.length) {
    return (
      <DeskSparkFrame
        eyebrow="Chunk Map"
        title="No busy chunks listed"
        summary="This capture didn't include chunk entity maps."
        main={
          <p className="m-0 font-mono text-xs text-muted-foreground">No hotspot data in this profile.</p>
        }
      />
    );
  }

  const painted = dimension ? mapHotspotsForDimension(hotspots, dimension) : [];

  return (
    <DeskSparkFrame
      eyebrow="Chunk Map"
      title="Chunk Map"
      summary="Chunk heat map · not live terrain. Drag to pan · scroll to zoom · click a square to inspect."
      status={
        <span className="font-mono text-[10px] uppercase text-muted-foreground">
          {painted.length} chunks
        </span>
      }
      action={
        <div className="flex flex-wrap gap-1" role="tablist" aria-label="Dimension">
          {dims.map((id) => {
            const on = id === dimension;
            return (
              <MetaButton
                key={id}
                type="button"
                role="tab"
                aria-selected={on}
                onClick={() => setDimension(id)}
                className={cn(
                  'py-1 px-2.5 text-xs transition-colors',
                  on
                    ? 'bg-[color:var(--wt-bg0)] font-semibold'
                    : 'text-muted-foreground hover:text-foreground',
                )}
              >
                {worldDimensionLabel(id)}
              </MetaButton>
            );
          })}
        </div>
      }
      main={
        painted.length ? (
          <div className="relative min-h-[min(62vh,640px)] h-full">
            <PanZoomChunkBoard hotspots={painted} onInspect={setSelected} />
          </div>
        ) : (
          <p className="m-0 font-mono text-xs text-muted-foreground">No chunks in this dimension…</p>
        )
      }
      aside={
        <>
          <div
            className="flex items-center gap-2 font-mono text-[10px] uppercase text-muted-foreground"
            aria-hidden
          >
            <span>Fewer</span>
            <span
              className="h-2 w-24 border border-border"
              style={{
                background:
                  'linear-gradient(90deg, color-mix(in srgb, var(--wt-ok) 25%, transparent), var(--wt-danger))',
              }}
            />
            <span>More entities</span>
          </div>
          {selected ? (
            <>
              <ChunkInspectFields hotspot={selected} />
              <MetaButton type="button" className="mt-3 text-xs" onClick={() => setSelected(null)}>
                Close
              </MetaButton>
            </>
          ) : (
            <p className="m-0 mt-3 font-mono text-xs text-muted-foreground">Click a square to inspect.</p>
          )}
        </>
      }
    />
  );
}
