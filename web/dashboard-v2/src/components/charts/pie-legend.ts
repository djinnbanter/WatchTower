export type PieLegendSegment = { name: string; value: number; fill: string };

export function pieLegendRows(
  segments: PieLegendSegment[],
): Array<PieLegendSegment & { sharePct: number }> {
  const total = segments.reduce((sum, row) => sum + row.value, 0);
  return segments.map((row) => ({
    ...row,
    sharePct: total > 0 ? (row.value / total) * 100 : 0,
  }));
}
