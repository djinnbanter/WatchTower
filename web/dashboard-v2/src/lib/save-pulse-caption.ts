export function lowTpsCaptions(
  lowTps7d: number | null,
  savePulse24h: number | null,
): { label: string; value: string }[] {
  const captions =
    lowTps7d != null
      ? [{ label: '7-day total', value: `${lowTps7d} min` }]
      : [{ label: 'Window', value: 'Past 24h' }];
  if (savePulse24h != null && savePulse24h > 0) {
    captions.push({ label: 'Save pulses', value: `${savePulse24h} min` });
  }
  return captions;
}
