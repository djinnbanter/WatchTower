import NumberFlow from '@number-flow/react';
import { cn } from '@/lib/utils';

export function ChartStatFlow({
  value,
  label,
  labelClassName,
  valueClassName,
  formatOptions,
  format,
  prefix,
  suffix,
  className,
}: {
  value: number;
  label?: string;
  labelClassName?: string;
  valueClassName?: string;
  formatOptions?: Intl.NumberFormatOptions;
  format?: any;
  prefix?: string;
  suffix?: string;
  className?: string;
}) {
  return (
    <div className={cn('inline-flex items-baseline gap-1.5 font-mono tabular-nums', className)}>
      {label ? <span className={cn('text-xs text-muted-foreground', labelClassName)}>{label}</span> : null}
      <div className={cn('inline-flex items-baseline', valueClassName)}>
        {prefix ? <span className="mr-0.5 text-muted-foreground">{prefix}</span> : null}
        <NumberFlow value={value} format={formatOptions ?? format} />
        {suffix ? <span className="ml-0.5 text-muted-foreground">{suffix}</span> : null}
      </div>
    </div>
  );
}
