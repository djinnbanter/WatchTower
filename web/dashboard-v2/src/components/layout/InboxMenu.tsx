import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Popover, PopoverContent, PopoverTrigger } from '@/components/ui/popover';
import { inboxOpenTarget, parseInboxPayload, type InboxItem } from '@/features/inbox/parse';
import { cn } from '@/lib/utils';
import { useNav, type PageId } from '@/nav';

const triggerClass =
  'border border-border bg-[color:var(--wt-bg1)] px-2.5 py-1 font-mono text-[0.68rem] text-foreground hover:bg-muted/40 active:scale-[0.98] transition-all cursor-pointer';

export function InboxMenu() {
  const { navigate } = useNav();
  const queryClient = useQueryClient();
  const [dismissErrors, setDismissErrors] = useState<Record<string, string>>({});
  const [dismissing, setDismissing] = useState<Set<string>>(() => new Set());

  const inboxQ = useQuery({
    queryKey: keys.inbox,
    queryFn: api.inbox,
    retry: false,
    refetchOnWindowFocus: true,
  });

  const items = inboxQ.isSuccess ? parseInboxPayload(inboxQ.data) : [];

  const handleDismiss = async (id: string) => {
    setDismissing((prev) => new Set(prev).add(id));
    try {
      await api.inboxDismiss(id);
      setDismissErrors((prev) => {
        const next = { ...prev };
        delete next[id];
        return next;
      });
      void queryClient.invalidateQueries({ queryKey: keys.inbox });
    } catch (err) {
      setDismissErrors((prev) => ({
        ...prev,
        [id]: err instanceof Error ? err.message : String(err),
      }));
    } finally {
      setDismissing((prev) => {
        const next = new Set(prev);
        next.delete(id);
        return next;
      });
    }
  };

  const handleOpen = (item: InboxItem) => {
    const target = inboxOpenTarget(item);
    if (!target) return;
    if (target.kind === 'external') {
      window.open(target.url, '_blank', 'noopener');
      return;
    }
    navigate(target.tab as PageId, {
      group: target.group,
      panel: target.panel,
    });
  };

  return (
    <Popover>
      <PopoverTrigger
        render={
          <button type="button" className={triggerClass} aria-label="Inbox notices" />
        }
      >
        Inbox{inboxQ.isSuccess ? ` (${items.length})` : ''}
      </PopoverTrigger>
      <PopoverContent align="end" sideOffset={6} className="w-80 max-w-[90vw] p-0">
        <div className="border-b border-border/80 px-2.5 py-2">
          <p className="font-mono text-[0.68rem] font-semibold uppercase tracking-wide text-foreground">
            Inbox
          </p>
        </div>

        <div className="max-h-72 overflow-y-auto">
          {inboxQ.isError ? (
            <p className="px-2.5 py-3 font-mono text-[0.68rem] text-muted-foreground">
              Could not load inbox.
            </p>
          ) : inboxQ.isSuccess && items.length === 0 ? (
            <p className="px-2.5 py-3 font-mono text-[0.68rem] text-muted-foreground">No notices.</p>
          ) : (
            <ul className="divide-y divide-border/60">
              {items.map((item) => (
                <li key={item.id} className="px-2.5 py-2">
                  <div className="flex items-start justify-between gap-2">
                    <button
                      type="button"
                      onClick={() => handleOpen(item)}
                      className={cn(
                        'min-w-0 flex-1 text-left',
                        inboxOpenTarget(item) ? 'cursor-pointer hover:underline' : 'cursor-default',
                      )}
                    >
                      <p className="truncate font-mono text-[0.68rem] font-semibold text-foreground">
                        {item.title}
                      </p>
                      {item.body ? (
                        <p className="truncate font-mono text-[0.62rem] text-muted-foreground">
                          {item.body}
                        </p>
                      ) : null}
                    </button>
                    <button
                      type="button"
                      onClick={() => void handleDismiss(item.id)}
                      disabled={dismissing.has(item.id)}
                      className="shrink-0 border border-border/80 px-1.5 py-0.5 font-mono text-[0.6rem] text-muted-foreground hover:bg-muted/40 hover:text-foreground disabled:opacity-50"
                    >
                      Dismiss
                    </button>
                  </div>
                  {dismissErrors[item.id] ? (
                    <p className="mt-1 font-mono text-[0.6rem] text-[color:var(--wt-bad)]">
                      {dismissErrors[item.id]}
                    </p>
                  ) : null}
                </li>
              ))}
            </ul>
          )}
        </div>
      </PopoverContent>
    </Popover>
  );
}
