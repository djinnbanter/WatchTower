import { type ReactNode } from 'react';
import { cn } from '@/lib/utils';
import { deskPageWrapperKey, flattenDeskStations } from './desk-page-keys';

/**
 * Shared page frame — full width fluid grid layout for high density operations with calibrated power-up cascade.
 * Establishes intentional macro-spacing between major operational stations.
 */
export function DeskPage({
  children,
  className,
}: {
  children: ReactNode;
  className?: string;
}) {
  const items = flattenDeskStations(children);

  return (
    <div
      id="main"
      className={cn('flex min-h-0 min-w-0 flex-1 flex-col overflow-y-auto bg-transparent', className)}
    >
      <div className="flex w-full flex-col gap-6 px-4 py-4 md:gap-7 md:px-6 md:py-5 lg:gap-8 lg:px-8">
        {items.map((child, i) => (
          <div key={deskPageWrapperKey(child, i)} className="min-w-0">
            {child}
          </div>
        ))}
      </div>
    </div>
  );
}
