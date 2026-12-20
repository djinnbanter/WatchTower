import { useCallback, useRef, useSyncExternalStore } from 'react';
import { axisStepMs, domainFor, quantiseNow, type Domain, type TimeAxis } from './timeAxis';

// One shared 1 s clock for every Live chart. It lives outside React: a tick changes nothing until a chart's
// own rounded reading changes, so the page and its view model never rebuild because a second passed.

let now = Date.now();
let timer: number | undefined;
const subs = new Set<() => void>();

function tick() {
  now = Date.now();
  subs.forEach((cb) => cb());
}

function onVisible() {
  if (document.hidden) {
    if (timer !== undefined) window.clearInterval(timer);
    timer = undefined;
  } else if (subs.size > 0 && timer === undefined) {
    tick();
    timer = window.setInterval(tick, 1000);
  }
}

function subscribe(cb: () => void): () => void {
  subs.add(cb);
  if (subs.size === 1) {
    now = Date.now();
    document.addEventListener('visibilitychange', onVisible);
    if (!document.hidden) timer = window.setInterval(tick, 1000);
  }
  return () => {
    subs.delete(cb);
    if (subs.size === 0) {
      document.removeEventListener('visibilitychange', onVisible);
      if (timer !== undefined) window.clearInterval(timer);
      timer = undefined;
    }
  };
}

/**
 * The x domain for a chart. While live it follows the clock in steps (see axisStepMs), so the chart re-renders
 * once per step, not once per second. A paused, history or custom window never subscribes to a moving value.
 * Returns the same array for the same two numbers, so memoised children see no change.
 */
export function useChartDomain(axis: TimeAxis): Domain {
  const step = axisStepMs(axis.spanMs);
  const follow = axis.live && !axis.fixed;
  const getSnap = useCallback(() => (follow ? quantiseNow(subs.size > 0 ? now : Date.now(), step) : 0), [follow, step]);
  const q = useSyncExternalStore(subscribe, getSnap, getSnap);
  const [lo, hi] = domainFor(axis, follow ? q : (axis.dataEndMs ?? quantiseNow(Date.now(), step)));
  return useStableDomain(lo, hi);
}

function useStableDomain(lo: number, hi: number): Domain {
  const ref = useRef<Domain>([lo, hi]);
  if (ref.current[0] !== lo || ref.current[1] !== hi) ref.current = [lo, hi];
  return ref.current;
}
