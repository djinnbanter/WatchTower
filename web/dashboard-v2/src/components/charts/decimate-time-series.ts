export function decimateTimeSeries<T>(
  data: T[],
  maxPoints = 200,
  _getX?: (d: T) => number,
): T[] {
  if (!data || data.length <= maxPoints || maxPoints <= 2) return data;

  const step = (data.length - 1) / (maxPoints - 1);
  const result: T[] = [data[0]];

  for (let i = 1; i < maxPoints - 1; i++) {
    const idx = Math.round(i * step);
    if (data[idx]) result.push(data[idx]);
  }

  result.push(data[data.length - 1]);
  return result;
}

export function downsampleByStep<T>(data: T[], step = 1): T[] {
  if (!data || step <= 1) return data;
  return data.filter((_, idx) => idx % step === 0);
}

export function downsampleTimeBuckets<T>(
  data: T[],
  bucketCount = 60,
  _startTimeMs?: number,
  _endTimeMs?: number,
): T[] {
  return decimateTimeSeries(data, bucketCount);
}
