import { hrefFor } from './pages';
import type { AuthSession } from '../auth/types';

/** Glyph paths for the footer links, copied from the desktop boards (`aside` footer of DeskCrashes and the others): a 20 unit grid. */
export const FOOTER_GLYPHS = {
  support: 'M3 6l7-3 7 3v8l-7 3-7-3z M3 6l7 3 7-3 M10 9v8',
  chevron: 'M7 4l6 6-6 6',
  /** Not on a desktop board (the phone sheet has the words only); a door-and-arrow drawn in the same style, for the collapsed rail. */
  signOut: 'M8 3H4v14h4 M12 6l4 4-4 4 M16 10H8',
} as const;

export type RailFooter = {
  support: { href: string; label: string };
  /** The signed-in person as a link to their account. Left out while nobody is signed in. */
  account: { href: string; label: string; name: string; role: string; initials: string } | null;
  canSignOut: boolean;
  /** Desktop Sign out, worded as the phone boards draw it. Left out when nobody is signed in or the server asks for no sign-in. */
  signOut: { label: string } | null;
};

/** "owner" reads "Owner", as the boards draw it. */
export function roleLabel(role: string | undefined): string {
  const r = (role ?? '').trim();
  return r ? r[0]!.toUpperCase() + r.slice(1).toLowerCase() : '';
}

/** One letter in the tile, upper case ("ella" gives "E"). */
export function initialsOf(name: string): string {
  const first = Array.from(name.trim())[0];
  return first ? first.toUpperCase() : '';
}

/**
 * What the rail footer shows. Support pack is its own page (`?tab=support`), the account link opens the Security
 * panel in Settings (own password, two-step sign-in and Minecraft link, open to every role).
 */
export function railFooter(session: Pick<AuthSession, 'authenticated' | 'username' | 'role' | 'auth_required'> | undefined): RailFooter {
  const canSignOut = Boolean(session?.authenticated && session.auth_required);
  const name = session?.authenticated ? (session.username ?? '').trim() : '';
  return {
    support: { href: hrefFor('support'), label: 'Support pack' },
    account: name
      ? { href: hrefFor('settings', { panel: 'security' }), label: 'Your account', name, role: roleLabel(session?.role), initials: initialsOf(name) }
      : null,
    canSignOut,
    signOut: canSignOut ? { label: 'Sign out' } : null,
  };
}
