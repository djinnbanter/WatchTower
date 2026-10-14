import { useEffect, useState, type CSSProperties } from 'react';
import { Progress as ProgressPrimitive } from '@base-ui/react/progress';
import { ProgressIndicator, ProgressTrack } from '@/components/ui/progress';
import { cn } from '@/lib/utils';
import { usePrefersReducedMotion } from '@/ui/motion';

/** Chunk industrial meter — Base UI Progress + diagonal hash fill. */
export function HashMeter({
  value,
  ink,
  className,
  trackClassName,
  'aria-label': ariaLabel,
}: {
  /** 0–100 */
  value: number;
  ink?: string;
  className?: string;
  trackClassName?: string;
  'aria-label'?: string;
}) {
  const reduced = usePrefersReducedMotion();
  const targetPct = Math.max(0, Math.min(100, value));
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    const raf = requestAnimationFrame(() => setMounted(true));
    return () => cancelAnimationFrame(raf);
  }, []);

  return (
    <ProgressPrimitive.Root value={mounted || reduced ? targetPct : 0} className={cn('w-full', className)}>
      <ProgressTrack
        className={cn(
          'relative flex h-3.5 w-full items-center overflow-hidden border border-border bg-background',
          trackClassName,
        )}
        aria-label={ariaLabel}
      >
        <ProgressIndicator
          className="wt-bar-hash h-full bg-transparent transition-all duration-300 ease-out"
          style={
            {
              '--wt-bar-ink': ink ?? 'var(--primary)',
            } as CSSProperties
          }
        />
      </ProgressTrack>
    </ProgressPrimitive.Root>
  );
}
