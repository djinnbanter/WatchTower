import { useSearch } from 'wouter/use-browser-location';
import { PageNotFound } from '../screens/States';
import { suggestPages } from '../screens/states-copy';

export default function NotFound() {
  const tab = new URLSearchParams(useSearch()).get('tab') ?? '';
  return <PageNotFound suggestions={suggestPages(tab)} />;
}
