import type { CSSProperties, ReactNode } from 'react';
import { cn } from '@/lib/utils';
import { PlatePowerBeam } from '@/ui/motion';

/** Bordered industrial plate — shared section shell across POC pages with optional power-on laser beam. */
export function Plate({
  children,
  className,
  style,
  onClick,
  id,
  role,
  powerBeam = false,
}: {
  children: ReactNode;
  className?: string;
  style?: CSSProperties;
  onClick?: () => void;
  id?: string;
  role?: string;
  powerBeam?: boolean;
}) {
  return (
    <div
      id={id}
      role={role}
      onClick={onClick}
      className={cn('wt-plate border border-border relative', powerBeam && 'wt-plate-beam-container', className)}
      style={style}
    >
      {powerBeam ? <PlatePowerBeam /> : null}
      {children}
    </div>
  );
}

