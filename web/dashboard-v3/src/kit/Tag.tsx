import type { ReactNode } from 'react';

export type Tone = 'neutral' | 'needs' | 'serious' | 'good' | 'alpha' | 'ink';

const COLORS: Record<Tone, string> = {
  neutral: 'var(--mute)',
  needs: 'var(--needs)',
  serious: 'var(--serious)',
  good: 'var(--good)',
  alpha: 'var(--mute)',
  ink: 'var(--ink)',
};

export function toneColor(tone: Tone): string {
  return COLORS[tone];
}

/** `fixed` is the list-row tag with a set width (DeskMods tag column). */
export function Tag({ tone = 'neutral', fixed = false, children }: { tone?: Tone; fixed?: boolean; children: ReactNode }) {
  return <span className={`k-tag k-tag-${tone}${fixed ? ' k-tag-fixed' : ''}`}>{children}</span>;
}
