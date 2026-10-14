import { useEffect } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import { Plate } from '../Plate';
import { MetaButton } from '@/components/ui/desk';
import { HashMeter } from '../charts';
import { hotspotTypeSharePct } from '@/features/spark/desk-spark-jobs';
import {
  array,
  entityTypeLabel,
  numeric,
  text,
  worldDimensionLabel,
  type UnknownRecord,
} from '@/features/spark/model';

export function ChunkInspectFields({ hotspot }: { hotspot: UnknownRecord }) {
  const dimension = text(hotspot.dimension);
  const chunkX = numeric(hotspot.chunk_x);
  const chunkZ = numeric(hotspot.chunk_z);
  const total = numeric(hotspot.total_entities);
  const topType = text(hotspot.top_type);
  const typeShare = hotspotTypeSharePct(hotspot);
  const hasBlockRange =
    hotspot.block_x_min != null
    && hotspot.block_x_max != null
    && hotspot.block_z_min != null
    && hotspot.block_z_max != null;
  const counts = array<UnknownRecord>(hotspot.entity_counts)
    .map((row) => ({ id: text(row.id), count: numeric(row.count) }))
    .filter((row) => row.id && row.count > 0)
    .sort((a, b) => b.count - a.count);
  const nearestChunks =
    hotspot.nearest_player_chunk_distance != null
      ? numeric(hotspot.nearest_player_chunk_distance)
      : null;
  const leadCount = counts[0]?.count ?? 0;

  return (
    <div className="flex min-h-0 flex-col">
      <div className="min-w-0">
        <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
          {worldDimensionLabel(dimension)}
        </p>
        <h2 className="m-0 mt-1 font-heading text-sm font-bold text-foreground">
          Chunk {chunkX}, {chunkZ}
        </h2>
        {hasBlockRange ? (
          <p className="m-0 mt-2 font-mono text-xs text-muted-foreground">
            Blocks ~{numeric(hotspot.block_x_min)}..{numeric(hotspot.block_x_max)},{' '}
            {numeric(hotspot.block_z_min)}..{numeric(hotspot.block_z_max)}
          </p>
        ) : null}
        <p className="m-0 mt-2 font-mono text-xs text-foreground">
          {total.toLocaleString()} entities
        </p>
        {typeShare != null && topType ? (
          <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
            Top type {entityTypeLabel(topType)}: {typeShare.toFixed(1)}%
          </p>
        ) : null}
        {nearestChunks != null ? (
          <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
            Nearest player: {nearestChunks} chunks away
          </p>
        ) : null}
      </div>

      {counts.length ? (
        <div className="mt-4 min-h-0 flex-1 overflow-auto">
          <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
            Entity types
          </p>
          <div className="mt-2 flex flex-col gap-2">
            {counts.map((row) => {
              const ofLead = leadCount > 0 ? (row.count / leadCount) * 100 : 0;
              return (
                <div key={row.id}>
                  <div className="flex items-center justify-between gap-3">
                    <span className="min-w-0 truncate font-mono text-xs text-foreground">
                      {entityTypeLabel(row.id)}
                    </span>
                    <span className="shrink-0 font-mono text-xs tabular-nums text-muted-foreground">
                      {row.count.toLocaleString()}
                    </span>
                  </div>
                  {leadCount > 0 ? (
                    <HashMeter
                      className="mt-1"
                      value={ofLead}
                      aria-label={`${entityTypeLabel(row.id)} relative share`}
                    />
                  ) : null}
                </div>
              );
            })}
          </div>
        </div>
      ) : null}
    </div>
  );
}

export function DeskChunkInspect({
  hotspot,
  onClose,
}: {
  hotspot: UnknownRecord;
  onClose: () => void;
}) {
  useEffect(() => {
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => {
      document.body.style.overflow = previousOverflow;
    };
  }, []);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [onClose]);

  return createPortal(
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4"
      role="dialog"
      aria-modal="true"
      aria-label="Chunk entity details"
    >
      <button type="button" className="absolute inset-0" aria-label="Close dialog" onClick={onClose} />
      <Plate className="relative z-[1] flex max-h-[min(36rem,88dvh)] w-full max-w-lg flex-col overflow-hidden bg-[color:var(--wt-bg1)] p-5">
        <div className="flex min-h-0 flex-1 items-start justify-between gap-3">
          <div className="min-h-0 min-w-0 flex-1">
            <ChunkInspectFields hotspot={hotspot} />
          </div>
          <MetaButton type="button" className="shrink-0 text-xs" onClick={onClose} aria-label="Close">
            <X size={12} className="mr-1 inline" />
            Close
          </MetaButton>
        </div>
      </Plate>
    </div>,
    document.body,
  );
}
