import { Suspense, lazy, useEffect, useLayoutEffect, useRef } from 'react';
import { Route, Switch } from 'wouter';
import { useSearch } from 'wouter/use-browser-location';
import { LoadingState } from '../kit/States';
import { PageBoundary } from '../screens/Boundary';
import { PAGES, scrollKey } from './pages';

const NotFound = lazy(() => import('../pages/NotFound'));
const lazyPages = PAGES.map((page) => ({ page, Component: lazy(page.load) }));

/** Y offsets by full URL query, so Back and Forward can put the reader where they were. */
const savedY = new Map<string, number>();

/**
 * Set by Back and Forward. Listened for at module load, before the router subscribes to popstate,
 * because the router re-renders inside its own popstate handler and the layout effect must already know.
 */
let popPending = false;
if (typeof window !== 'undefined') {
  window.addEventListener('popstate', () => { popPending = true; });
}

/** Keeps trying for about two seconds while the page and its data fill in. */
function restoreY(y: number, tries = 120): void {
  window.scrollTo(0, y);
  if (tries > 0 && Math.abs(window.scrollY - y) > 2) window.requestAnimationFrame(() => restoreY(y, tries - 1));
}

/** New page or tab: back to the top. Filters, search and the window keep the place. Back and Forward restore the old place. A hash link is left to the page. */
function useScrollReset(search: string): void {
  const key = scrollKey(search);
  const lastKey = useRef(key);
  const searchRef = useRef(search);

  useEffect(() => {
    if ('scrollRestoration' in history) history.scrollRestoration = 'manual';
    const onScroll = () => { savedY.set(searchRef.current, window.scrollY); };
    window.addEventListener('scroll', onScroll, { passive: true });
    return () => {
      window.removeEventListener('scroll', onScroll);
    };
  }, []);

  useLayoutEffect(() => {
    searchRef.current = search;
    const changed = lastKey.current !== key;
    lastKey.current = key;
    const wasPop = popPending;
    popPending = false;
    if (window.location.hash) return;
    if (wasPop) {
      restoreY(savedY.get(search) ?? 0);
      return;
    }
    if (changed) window.scrollTo(0, 0);
  }, [key, search]);
}

export function Router() {
  const search = useSearch();
  useScrollReset(search);
  return (
    <Suspense fallback={<LoadingState what="page" />}>
      <Switch>
        {lazyPages.map(({ page, Component }) => (
          <Route key={page.id} path={page.path}>
            <PageBoundary page={page.label} resetKey={search}>
              <Component />
            </PageBoundary>
          </Route>
        ))}
        <Route>
          <PageBoundary page="Not found" resetKey={search}>
            <NotFound />
          </PageBoundary>
        </Route>
      </Switch>
    </Suspense>
  );
}
