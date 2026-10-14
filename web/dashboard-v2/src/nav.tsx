import {
  createContext,
  startTransition,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react';
import { resolveDeskTab } from './app/tab-aliases';
import { implementedPages } from './nav-items';

export type PageId =
  | 'overview'
  | 'issues'
  | 'live'
  | 'crashes'
  | 'insights'
  | 'session'
  | 'startup'
  | 'spark'
  | 'logs'
  | 'mods'
  | 'mod-tree'
  | 'backups'
  | 'activity'
  | 'sources'
  | 'docs'
  | 'roadmap'
  | 'settings'
  | 'kit';

export interface RouteParams {
  tab?: PageId;
  view?: string;
  panel?: string;
  mod?: string;
  issue?: string;
  group?: string;
  wiki?: string;
  filter?: string;
  tail?: string;
  setup?: string;
  profile?: string;
  finding?: string;
  source?: string;
}

type NavContextValue = {
  page: PageId;
  setPage: (id: PageId) => void;
  params: RouteParams;
  setRoute: (params: Partial<RouteParams>, replace?: boolean) => void;
  navigate: (tab: PageId, extra?: Partial<RouteParams>) => void;
};

const NavContext = createContext<NavContextValue | null>(null);

const IMPLEMENTED: PageId[] = implementedPages(import.meta.env.DEV);

export function isPageReady(id: PageId): boolean {
  return IMPLEMENTED.includes(id);
}

function parseUrlParams(): RouteParams {
  if (typeof window === 'undefined') return { tab: 'overview' };
  const search = new URLSearchParams(window.location.search);
  let tab = resolveDeskTab(search, IMPLEMENTED) as PageId;
  let view = search.get('view') || undefined;
  // Legacy Mods → Tree strip → standalone Mod Tree page
  if (tab === 'mods' && view === 'tree') {
    tab = 'mod-tree';
    view = undefined;
  }
  return {
    tab,
    view,
    panel: search.get('panel') || undefined,
    mod: search.get('mod') || undefined,
    issue: search.get('issue') || undefined,
    group: search.get('group') || undefined,
    wiki: search.get('wiki') || undefined,
    filter: search.get('filter') || undefined,
    tail: search.get('tail') || undefined,
    setup: search.get('setup') || undefined,
    profile: search.get('profile') || undefined,
    finding: search.get('finding') || undefined,
    source: search.get('source') || undefined,
  };
}

export function NavProvider({ children }: { children: ReactNode }) {
  const [params, setParamsState] = useState<RouteParams>(parseUrlParams);

  useEffect(() => {
    const onPopState = () => {
      setParamsState(parseUrlParams());
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  const setRoute = useCallback((newParams: Partial<RouteParams>, replace = false) => {
    setParamsState((prev) => {
      const merged: RouteParams = { ...prev, ...newParams };
      if (merged.tab === 'mods' && merged.view === 'tree') {
        merged.tab = 'mod-tree';
        merged.view = undefined;
      }
      const search = new URLSearchParams();
      if (merged.tab && merged.tab !== 'overview') search.set('tab', merged.tab);
      if (merged.view) search.set('view', merged.view);
      if (merged.panel) search.set('panel', merged.panel);
      if (merged.mod) search.set('mod', merged.mod);
      if (merged.issue) search.set('issue', merged.issue);
      if (merged.group) search.set('group', merged.group);
      if (merged.wiki) search.set('wiki', merged.wiki);
      if (merged.filter) search.set('filter', merged.filter);
      if (merged.tail) search.set('tail', merged.tail);
      if (merged.setup) search.set('setup', merged.setup);
      if (merged.profile) search.set('profile', merged.profile);
      if (merged.finding) search.set('finding', merged.finding);
      if (merged.source) search.set('source', merged.source);

      const qs = search.toString();
      const url = qs ? `?${qs}` : window.location.pathname;
      if (replace) {
        window.history.replaceState(null, '', url);
      } else {
        window.history.pushState(null, '', url);
      }
      return merged;
    });
  }, []);

  const setPage = useCallback(
    (id: PageId) => {
      if (!isPageReady(id)) return;
      startTransition(() => {
        setRoute({
          tab: id,
          view: undefined,
          panel: undefined,
          mod: undefined,
          issue: undefined,
          group: undefined,
          wiki: undefined,
          filter: undefined,
          profile: undefined,
          finding: undefined,
          source: undefined,
        });
      });
    },
    [setRoute],
  );

  const navigate = useCallback(
    (tab: PageId, extra?: Partial<RouteParams>) => {
      if (!isPageReady(tab)) return;
      startTransition(() => {
        setRoute({ tab, ...extra });
      });
    },
    [setRoute],
  );

  const page = (params.tab || 'overview') as PageId;
  const value = useMemo(
    () => ({ page, setPage, params, setRoute, navigate }),
    [page, setPage, params, setRoute, navigate],
  );

  return <NavContext.Provider value={value}>{children}</NavContext.Provider>;
}

export function useNav() {
  const ctx = useContext(NavContext);
  if (!ctx) throw new Error('useNav must be used within NavProvider');
  return ctx;
}

