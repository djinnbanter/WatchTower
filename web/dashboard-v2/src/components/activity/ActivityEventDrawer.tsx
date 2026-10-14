import { useState } from 'react';
import { Sheet, SheetContent, SheetHeader, SheetTitle } from '@/components/ui/sheet';
import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import type { ActivityAuditRow } from './activityFixtures';
import {
  Copy,
  CheckCircle2,
  ExternalLink,
  Activity,
  Terminal,
  Clock,
  User,
  FileCode,
  Layers,
} from 'lucide-react';
import { useNav } from '../../nav';
import { cn } from '@/lib/utils';
import { VIEW_ONLY_TITLE } from '@/app/permissions';

export function ActivityEventDrawer({
  event,
  open,
  onClose,
  canPin,
  onPin,
}: {
  event: ActivityAuditRow | null;
  open: boolean;
  onClose: () => void;
  canPin?: boolean;
  onPin?: () => void;
}) {
  const { setPage } = useNav();
  const [copiedJson, setCopiedJson] = useState(false);

  if (!event) return null;

  const handleCopyJson = () => {
    navigator.clipboard.writeText(JSON.stringify(event.rawPayload, null, 2));
    setCopiedJson(true);
    setTimeout(() => setCopiedJson(false), 1500);
  };

  const handleDeepLink = () => {
    if (event.deepLink?.page) {
      setPage(event.deepLink.page);
      onClose();
    }
  };

  return (
    <Sheet open={open} onOpenChange={(v) => !v && onClose()}>
      <SheetContent
        side="right"
        className="w-full sm:max-w-xl p-0 bg-[color:var(--wt-bg1)] border-l border-[color:var(--wt-line)] flex flex-col font-mono text-xs overflow-hidden"
      >
        {/* Drawer Header */}
        <SheetHeader className="p-5 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] space-y-2">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2">
              <Badge
                variant="outline"
                className={cn(
                  'text-[0.65rem] uppercase font-bold rounded-none',
                  event.severity === 'ok' ? 'border-emerald-500/40 text-emerald-400 bg-emerald-500/10' :
                  event.severity === 'info' ? 'border-sky-500/40 text-sky-400 bg-sky-500/10' :
                  event.severity === 'warn' ? 'border-amber-500/40 text-amber-400 bg-amber-500/10' :
                  'border-rose-500/40 text-rose-400 bg-rose-500/10'
                )}
              >
                {event.category}
              </Badge>
              <span className="text-muted-foreground text-[0.7rem]">{event.relativeTime}</span>
            </div>

            <span className="text-[0.68rem] text-muted-foreground font-mono">{event.id}</span>
          </div>

          <SheetTitle className="text-base font-bold text-foreground tracking-tight m-0 font-mono text-left">
            {event.title}
          </SheetTitle>

          <p className="font-sans text-xs text-muted-foreground leading-relaxed m-0 text-left">
            {event.summary}
          </p>
        </SheetHeader>

        {/* Drawer Scrollable Body */}
        <div className="flex-1 overflow-y-auto p-5 space-y-5">
          {/* Metadata Grid */}
          <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3.5 space-y-2 font-mono">
            <div className="flex items-center justify-between text-[0.7rem] border-b border-[color:var(--wt-line)] pb-1.5">
              <span className="text-muted-foreground flex items-center gap-1.5 font-sans">
                <Clock size={11} /> Timestamp (UTC)
              </span>
              <span className="text-foreground font-semibold">{event.timestamp}</span>
            </div>

            <div className="flex items-center justify-between text-[0.7rem] border-b border-[color:var(--wt-line)] pb-1.5">
              <span className="text-muted-foreground flex items-center gap-1.5 font-sans">
                <User size={11} /> Actor / Initiator
              </span>
              <span className="text-foreground font-semibold">{event.actor}</span>
            </div>

            <div className="flex items-center justify-between text-[0.7rem]">
              <span className="text-muted-foreground flex items-center gap-1.5 font-sans">
                <Layers size={11} /> Source Component
              </span>
              <span className="text-muted-foreground truncate max-w-xs">{event.source}</span>
            </div>
          </div>

          {/* Vitals Snapshot (if present) */}
          {event.vitals && (
            <div className="space-y-2">
              <span className="text-[0.68rem] uppercase font-bold text-muted-foreground font-mono flex items-center gap-1.5">
                <Activity size={11} className="text-primary" />
                Snapshot Server Vitals at Event Time
              </span>

              <div className="grid grid-cols-2 gap-2">
                <div className="p-2.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]">
                  <span className="text-[0.65rem] text-muted-foreground block font-sans">Tick Rate / MSPT</span>
                  <strong className="text-foreground text-xs font-mono">{event.vitals.tps} · {event.vitals.mspt}</strong>
                </div>

                <div className="p-2.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]">
                  <span className="text-[0.65rem] text-muted-foreground block font-sans">JVM Heap Memory</span>
                  <strong className="text-foreground text-xs font-mono">{event.vitals.heap}</strong>
                </div>

                <div className="p-2.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]">
                  <span className="text-[0.65rem] text-muted-foreground block font-sans">Player Concurrency</span>
                  <strong className="text-foreground text-xs font-mono">{event.vitals.players}</strong>
                </div>

                <div className="p-2.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]">
                  <span className="text-[0.65rem] text-muted-foreground block font-sans">Dimension Location</span>
                  <strong className="text-foreground text-xs truncate block font-mono">{event.vitals.dimension}</strong>
                </div>
              </div>
            </div>
          )}

          {/* Diff Snippet (for mod/config updates) */}
          {event.diffSnippet && (
            <div className="space-y-2">
              <span className="text-[0.68rem] uppercase font-bold text-muted-foreground font-mono flex items-center gap-1.5">
                <FileCode size={11} className="text-primary" />
                File Mutation Delta ({event.diffSnippet.file})
              </span>

              <div className="p-3 bg-zinc-950 border border-[color:var(--wt-line)] text-zinc-300 text-xs font-mono space-y-1">
                <div className="text-rose-400 flex items-center gap-1.5">
                  <span>-</span>
                  <code>{event.diffSnippet.oldValue}</code>
                </div>
                <div className="text-emerald-400 flex items-center gap-1.5">
                  <span>+</span>
                  <code>{event.diffSnippet.newValue}</code>
                </div>
              </div>
            </div>
          )}

          {/* Evidence Snippet / Stack Trace */}
          {event.evidenceSnippet && (
            <div className="space-y-2">
              <span className="text-[0.68rem] uppercase font-bold text-muted-foreground font-mono flex items-center gap-1.5">
                <Terminal size={11} className="text-primary" />
                Captured Log Evidence / Trace
              </span>

              <pre className="p-3 bg-zinc-950 border border-[color:var(--wt-line)] text-zinc-300 text-[0.68rem] leading-relaxed overflow-x-auto select-text m-0 font-mono">
                {event.evidenceSnippet}
              </pre>
            </div>
          )}

          {/* Raw JSON Audit Payload */}
          <div className="space-y-2">
            <div className="flex items-center justify-between">
              <span className="text-[0.68rem] uppercase font-bold text-muted-foreground font-mono">
                Raw Audit Event Payload (JSON)
              </span>

              <button
                type="button"
                onClick={handleCopyJson}
                className="text-[0.68rem] font-mono text-muted-foreground hover:text-foreground flex items-center gap-1 cursor-pointer bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] px-2 py-0.5 active:scale-[0.98] transition-transform"
              >
                {copiedJson ? <CheckCircle2 size={10} className="text-emerald-400" /> : <Copy size={10} />}
                {copiedJson ? 'Copied' : 'Copy JSON'}
              </button>
            </div>

            <pre className="p-3.5 bg-zinc-950 border border-[color:var(--wt-line)] text-zinc-300 text-[0.68rem] leading-relaxed overflow-x-auto select-text m-0 font-mono">
              {JSON.stringify(event.rawPayload, null, 2)}
            </pre>
          </div>
        </div>

        {/* Drawer Footer Actions */}
        <div className="p-4 border-t border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] flex items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <MetaButton
              type="button"
              onClick={onClose}
              className="py-1.5 px-3 font-mono text-xs active:scale-[0.98] transition-transform"
            >
              Close
            </MetaButton>

            {canPin ? (
              <MetaButton
                type="button"
                disabled={!canPin}
                title={canPin ? undefined : VIEW_ONLY_TITLE}
                onClick={() => onPin?.()}
                className="py-1.5 px-3 font-mono text-xs active:scale-[0.98] transition-transform"
              >
                Pin incident
              </MetaButton>
            ) : null}
          </div>

          {event.deepLink && (
            <MetaButton
              type="button"
              onClick={handleDeepLink}
              className="py-1.5 px-3.5 font-bold font-mono text-xs border-primary/50 bg-primary/15 text-primary hover:bg-primary/25 active:scale-[0.98] transition-transform"
            >
              <span>{event.deepLink.label}</span>
              <ExternalLink size={11} className="ml-1.5 inline" />
            </MetaButton>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}
