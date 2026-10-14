import { DeskScheduleHeatmap } from '@/components/charts/DeskScheduleHeatmap';
import { cn } from '@/lib/utils';

export type HeatmapColumn = {
  bin: number;
  bins: Array<{ count: number; bin: number; date: Date }>;
};

/** Build heatmap matrix from dense [row][col] (0–1 values). */
export function matrixToHeatmapColumns(
  _rows: string[],
  _cols: string[],
  values: number[][],
  baseDate = new Date(),
): HeatmapColumn[] {
  const colCount = values[0]?.length ?? _cols.length;
  const rowCount = values.length || _rows.length;

  return Array.from({ length: colCount }, (_, ci) => ({
    bin: ci,
    bins: Array.from({ length: rowCount }, (_, ri) => {
      const count = values[ri]?.[ci] ?? 0;
      const date = new Date(baseDate);
      date.setHours(ci, 0, 0, 0);
      date.setDate(date.getDate() - (rowCount - 1 - ri));
      return { count, bin: ri, date };
    }),
  }));
}

export function WtHeatmap({
  data,
  className,
}: {
  data: HeatmapColumn[];
  className?: string;
}) {
  // Convert HeatmapColumn[] to matrix
  const rowCount = data[0]?.bins.length || 7;
  const colCount = data.length || 24;
  const matrix: number[][] = Array.from({ length: rowCount }, () => Array(colCount).fill(0));

  data.forEach((col, ci) => {
    col.bins.forEach((b, ri) => {
      if (matrix[ri]) matrix[ri][ci] = b.count;
    });
  });

  return (
    <div className={cn('w-full', className)}>
      <DeskScheduleHeatmap mode="mspt" values={matrix} />
    </div>
  );
}
