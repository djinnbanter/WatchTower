/**
 * True when animation should be skipped: the account asks for less motion, or the computer does.
 * Code that animates in script (number flow, chart growth) checks this; CSS reads data-motion and --motion.
 */
export function motionReduced(root: Pick<HTMLElement, 'getAttribute'> | undefined = typeof document === 'undefined' ? undefined : document.documentElement): boolean {
  if (root?.getAttribute('data-motion') === 'reduce') return true;
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}
