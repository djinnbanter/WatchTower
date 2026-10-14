import { DeskPage } from './DeskPage';
import { Plate } from '../Plate';
import { Skeleton } from '@/components/ui/skeleton';
import type { PageId } from '@/nav';

export function LiveSkeleton() {
  return (
    <DeskPage>
      {/* Header Skeleton */}
      <div className="flex flex-col gap-1 pb-1">
        <div className="flex items-center justify-between gap-4">
          <div>
            <Skeleton className="h-3 w-16 mb-2 bg-muted/60" />
            <Skeleton className="h-7 w-72 mb-1.5" />
            <Skeleton className="h-3.5 w-96 max-w-full bg-muted/70" />
          </div>
          <div className="hidden sm:flex items-center gap-2">
            <Skeleton className="h-6 w-28 bg-muted/60" />
            <Skeleton className="h-6 w-48 bg-muted/80" />
          </div>
        </div>
      </div>

      {/* 6 Hero Arc Gauges Skeleton */}
      <Plate className="p-4 sm:p-5 bg-[color:var(--wt-bg1)] border-border">
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6 place-items-center">
          {Array.from({ length: 6 }).map((_, i) => (
            <div key={i} className="flex flex-col items-center justify-center p-2 w-full space-y-2">
              <div className="relative h-[138px] w-[138px] flex items-center justify-center rounded-full border border-dashed border-border/60 bg-muted/10">
                <div className="flex flex-col items-center gap-1">
                  <Skeleton className="h-6 w-14" />
                  <Skeleton className="h-3 w-10 bg-muted/60" />
                </div>
              </div>
              <Skeleton className="h-3 w-16 bg-muted/50" />
            </div>
          ))}
        </div>
      </Plate>

      {/* Diagnostics Bar Skeleton */}
      <Plate className="px-4 py-3 bg-muted/10 flex flex-wrap items-center justify-between gap-3 border-border">
        <div className="flex items-center gap-6">
          <Skeleton className="h-4 w-28 bg-muted/60" />
          <Skeleton className="h-4 w-32 bg-muted/60" />
          <Skeleton className="h-4 w-36 bg-muted/60" />
        </div>
        <Skeleton className="h-4 w-36 bg-muted/70" />
      </Plate>

      {/* 4 Game Vitals Charts Grid Skeleton */}
      <div className="space-y-2">
        <div className="flex items-center justify-between">
          <Skeleton className="h-5 w-48" />
          <Skeleton className="h-3 w-32 bg-muted/50" />
        </div>
        <div className="grid gap-2.5 md:grid-cols-2 2xl:grid-cols-4">
          {Array.from({ length: 4 }).map((_, i) => (
            <Plate key={i} className="flex flex-col overflow-hidden bg-[color:var(--wt-bg1)]">
              <div className="flex items-center justify-between border-b border-border px-3.5 py-2.5 bg-[color:var(--wt-bg3)]">
                <div className="space-y-1">
                  <Skeleton className="h-4 w-20" />
                  <Skeleton className="h-2.5 w-32 bg-muted/60" />
                </div>
                <Skeleton className="h-6 w-14" />
              </div>
              <div className="p-3.5 space-y-2">
                <Skeleton className="h-28 w-full bg-muted/20" />
              </div>
            </Plate>
          ))}
        </div>
      </div>

      {/* Host Resources Charts Grid Skeleton */}
      <div className="space-y-2">
        <Skeleton className="h-5 w-56" />
        <div className="grid gap-2.5 md:grid-cols-2">
          {Array.from({ length: 2 }).map((_, i) => (
            <Plate key={i} className="flex flex-col overflow-hidden bg-[color:var(--wt-bg1)]">
              <div className="flex items-center justify-between border-b border-border px-3.5 py-2.5 bg-[color:var(--wt-bg3)]">
                <Skeleton className="h-4 w-24" />
                <Skeleton className="h-6 w-16" />
              </div>
              <div className="p-3.5">
                <Skeleton className="h-28 w-full bg-muted/20" />
              </div>
            </Plate>
          ))}
        </div>
      </div>
    </DeskPage>
  );
}

export function OverviewSkeleton() {
  return (
    <DeskPage>
      {/* Header Skeleton */}
      <div className="flex flex-col gap-1 pb-1">
        <Skeleton className="h-3 w-16 mb-2 bg-muted/60" />
        <Skeleton className="h-7 w-64 mb-1.5" />
        <Skeleton className="h-3.5 w-80 bg-muted/70" />
      </div>

      {/* 4 Instrument Vitals Grid Skeleton */}
      <div className="grid grid-cols-2 gap-px bg-border *:bg-card xl:grid-cols-4">
        {Array.from({ length: 4 }).map((_, i) => (
          <div key={i} className="p-3.5 space-y-2">
            <div className="flex items-center justify-between">
              <Skeleton className="h-3 w-16 bg-muted/60" />
              <Skeleton className="h-4 w-12 bg-muted/70" />
            </div>
            <Skeleton className="h-7 w-20" />
            <Skeleton className="h-3 w-28 bg-muted/50" />
          </div>
        ))}
      </div>

      {/* Incident / Mission Status Banner */}
      <Plate className="p-4 bg-[color:var(--wt-bg1)] flex items-center justify-between gap-4">
        <div className="space-y-1.5 flex-1">
          <Skeleton className="h-5 w-48" />
          <Skeleton className="h-3.5 w-3/4 bg-muted/70" />
        </div>
        <Skeleton className="h-8 w-28 bg-muted/80 shrink-0" />
      </Plate>

      {/* 2-Column Overview Split */}
      <div className="grid gap-3.5 lg:grid-cols-12">
        <div className="space-y-3 lg:col-span-8">
          <Plate className="p-4 space-y-3 bg-[color:var(--wt-bg1)]">
            <Skeleton className="h-5 w-36" />
            <Skeleton className="h-32 w-full bg-muted/20" />
          </Plate>
          <Plate className="p-4 space-y-2 bg-[color:var(--wt-bg1)]">
            <Skeleton className="h-4 w-40" />
            <Skeleton className="h-16 w-full bg-muted/20" />
          </Plate>
        </div>
        <div className="space-y-3 lg:col-span-4">
          <Plate className="p-4 space-y-3 bg-[color:var(--wt-bg1)]">
            <Skeleton className="h-5 w-32" />
            <div className="space-y-2">
              <Skeleton className="h-10 w-full bg-muted/30" />
              <Skeleton className="h-10 w-full bg-muted/30" />
              <Skeleton className="h-10 w-full bg-muted/30" />
            </div>
          </Plate>
        </div>
      </div>
    </DeskPage>
  );
}

export function InsightsSkeleton() {
  return (
    <DeskPage>
      {/* Header Skeleton */}
      <div className="flex items-center justify-between pb-1">
        <div>
          <Skeleton className="h-3 w-16 mb-2 bg-muted/60" />
          <Skeleton className="h-7 w-60 mb-1.5" />
          <Skeleton className="h-3.5 w-96 max-w-full bg-muted/70" />
        </div>
        <Skeleton className="h-7 w-24 bg-muted/70" />
      </div>

      {/* 9-Subtab Strip Skeleton */}
      <div className="flex flex-wrap items-center gap-1.5 border-b border-border pb-2.5">
        {Array.from({ length: 9 }).map((_, i) => (
          <Skeleton key={i} className="h-6 w-20 bg-muted/60" />
        ))}
      </div>

      {/* 4 KPIs */}
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
        {Array.from({ length: 4 }).map((_, i) => (
          <Plate key={i} className="p-3.5 space-y-2 bg-[color:var(--wt-bg1)]">
            <Skeleton className="h-3 w-20 bg-muted/60" />
            <Skeleton className="h-7 w-24" />
            <Skeleton className="h-3 w-16 bg-muted/50" />
          </Plate>
        ))}
      </div>

      {/* Charts Grid */}
      <div className="grid gap-3.5 lg:grid-cols-2">
        <Plate className="p-4 space-y-3 bg-[color:var(--wt-bg1)]">
          <Skeleton className="h-5 w-36" />
          <Skeleton className="h-44 w-full bg-muted/20" />
        </Plate>
        <Plate className="p-4 space-y-3 bg-[color:var(--wt-bg1)]">
          <Skeleton className="h-5 w-36" />
          <Skeleton className="h-44 w-full bg-muted/20" />
        </Plate>
      </div>
    </DeskPage>
  );
}

export function TriageDeskSkeleton() {
  return (
    <DeskPage>
      {/* Header */}
      <div className="flex items-center justify-between pb-1">
        <div>
          <Skeleton className="h-3 w-16 mb-2 bg-muted/60" />
          <Skeleton className="h-7 w-56 mb-1.5" />
          <Skeleton className="h-3.5 w-80 bg-muted/70" />
        </div>
        <div className="flex gap-2">
          <Skeleton className="h-7 w-20 bg-muted/60" />
          <Skeleton className="h-7 w-24 bg-muted/80" />
        </div>
      </div>

      {/* Filter Tabs */}
      <div className="flex items-center gap-1.5 border-b border-border pb-2">
        <Skeleton className="h-6 w-16 bg-muted/80" />
        <Skeleton className="h-6 w-20 bg-muted/60" />
        <Skeleton className="h-6 w-16 bg-muted/60" />
        <Skeleton className="h-6 w-24 bg-muted/60" />
      </div>

      {/* 2-Column Desk: List + Detail */}
      <div className="grid gap-3.5 lg:grid-cols-12 min-h-[420px]">
        <div className="space-y-2 lg:col-span-5">
          {Array.from({ length: 5 }).map((_, i) => (
            <Plate key={i} className="p-3 space-y-1.5 bg-[color:var(--wt-bg1)]">
              <div className="flex items-center justify-between">
                <Skeleton className="h-4 w-32" />
                <Skeleton className="h-3.5 w-12 bg-muted/60" />
              </div>
              <Skeleton className="h-3 w-48 bg-muted/60" />
            </Plate>
          ))}
        </div>
        <div className="lg:col-span-7">
          <Plate className="h-full p-4 space-y-3 bg-[color:var(--wt-bg1)] min-h-[300px]">
            <Skeleton className="h-6 w-48" />
            <Skeleton className="h-3.5 w-3/4 bg-muted/60" />
            <Skeleton className="h-36 w-full bg-muted/20 mt-4" />
            <div className="space-y-2 pt-2">
              <Skeleton className="h-3.5 w-full bg-muted/40" />
              <Skeleton className="h-3.5 w-5/6 bg-muted/40" />
            </div>
          </Plate>
        </div>
      </div>
    </DeskPage>
  );
}

export function TableListSkeleton() {
  return (
    <DeskPage>
      {/* Header */}
      <div className="flex items-center justify-between pb-1">
        <div>
          <Skeleton className="h-3 w-16 mb-2 bg-muted/60" />
          <Skeleton className="h-7 w-48 mb-1.5" />
          <Skeleton className="h-3.5 w-72 bg-muted/70" />
        </div>
        <Skeleton className="h-7 w-28 bg-muted/80" />
      </div>

      {/* Filter / Search Bar */}
      <div className="flex items-center justify-between gap-3 border-b border-border pb-2.5">
        <Skeleton className="h-7 w-64 bg-muted/60" />
        <div className="flex gap-1.5">
          <Skeleton className="h-6 w-16 bg-muted/60" />
          <Skeleton className="h-6 w-16 bg-muted/60" />
        </div>
      </div>

      {/* Table Rows Skeleton */}
      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className="flex items-center justify-between border-b border-border px-4 py-2.5 bg-[color:var(--wt-bg3)]">
          <Skeleton className="h-3 w-28 bg-muted/60" />
          <Skeleton className="h-3 w-20 bg-muted/60" />
          <Skeleton className="h-3 w-24 bg-muted/60" />
          <Skeleton className="h-3 w-16 bg-muted/60" />
        </div>
        <div className="divide-y divide-border/60">
          {Array.from({ length: 7 }).map((_, i) => (
            <div key={i} className="flex items-center justify-between px-4 py-3">
              <div className="space-y-1">
                <Skeleton className="h-4 w-40" />
                <Skeleton className="h-2.5 w-24 bg-muted/50" />
              </div>
              <Skeleton className="h-4 w-20 bg-muted/60" />
              <Skeleton className="h-4 w-28 bg-muted/60" />
              <Skeleton className="h-5 w-14 bg-muted/70" />
            </div>
          ))}
        </div>
      </Plate>
    </DeskPage>
  );
}

export function GenericPageSkeleton() {
  return (
    <DeskPage>
      <div className="flex items-center justify-between pb-1">
        <div>
          <Skeleton className="h-3 w-16 mb-2 bg-muted/60" />
          <Skeleton className="h-7 w-44 mb-1.5" />
          <Skeleton className="h-3.5 w-64 bg-muted/70" />
        </div>
      </div>
      <div className="flex gap-2 border-b border-border pb-2">
        <Skeleton className="h-6 w-20 bg-muted/70" />
        <Skeleton className="h-6 w-20 bg-muted/50" />
        <Skeleton className="h-6 w-20 bg-muted/50" />
      </div>
      <Plate className="p-5 space-y-4 bg-[color:var(--wt-bg1)]">
        <Skeleton className="h-5 w-40" />
        <Skeleton className="h-20 w-full bg-muted/20" />
        <Skeleton className="h-32 w-full bg-muted/20" />
      </Plate>
    </DeskPage>
  );
}

export function PageSkeleton({ page }: { page: PageId }) {
  if (page === 'live') return <LiveSkeleton />;
  if (page === 'overview') return <OverviewSkeleton />;
  if (page === 'insights') return <InsightsSkeleton />;
  if (page === 'issues' || page === 'crashes' || page === 'spark') return <TriageDeskSkeleton />;
  if (page === 'mods' || page === 'backups' || page === 'logs' || page === 'session' || page === 'activity') {
    return <TableListSkeleton />;
  }
  return <GenericPageSkeleton />;
}
