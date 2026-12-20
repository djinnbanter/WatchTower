import { navigate, useSearch } from 'wouter/use-browser-location';
import { virtualPath } from './pages';

/** Routes on the `?tab=` query, the form the server's links and v2 use. */
export function useTabLocation(): [string, typeof navigate] {
  return [virtualPath(useSearch()), navigate];
}
