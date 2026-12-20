import { useEffect, useRef } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { saveAppearance } from '../../auth/api';
import { SESSION_KEY, useSession } from '../../auth/useSession';
import type { AuthSession } from '../../auth/types';
import { useToast } from '../../kit/Toast';
import { ZONE_SAVE_FAILED, ZONE_STORAGE_KEY, ZONE_SYNCED_KEY, accountError, canSyncPrefs, decideZoneEffect, parseZonePref, sessionWithZone } from './accountView';

function read(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function markSynced() {
  try {
    localStorage.setItem(ZONE_SYNCED_KEY, '1');
  } catch {
    // private mode: the move runs again next time, which is harmless
  }
}

/**
 * Once per browser: if the account has no zone and v2 left a zone in this browser, send it up; if the account has
 * one, nothing moves. The app shell mounts it once, so it runs on every page after sign in. Secrets never pass through here.
 */
export function useZoneMigration(): void {
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const done = useRef(false);
  const busy = useRef(false);
  const failed = useRef(false);
  const canSync = canSyncPrefs(session);
  const server = session?.ui_timezone;

  useEffect(() => {
    if (!session) {
      done.current = false;
      failed.current = false;
      return;
    }
    if (failed.current) return;
    const plan = decideZoneEffect({ canSync, done: done.current, serverZone: server, local: parseZonePref(read(ZONE_STORAGE_KEY)), synced: read(ZONE_SYNCED_KEY) === '1' });
    if (!plan.run) return;
    if (!plan.push) {
      done.current = true;
      markSynced();
      return;
    }
    if (busy.current) return;
    busy.current = true;
    saveAppearance({ timezone: plan.push })
      .then((reply) => {
        qc.setQueryData<AuthSession>(SESSION_KEY, (prev) => (prev ? sessionWithZone(prev, reply) : prev));
        markSynced();
        done.current = true;
      })
      .catch((err) => {
        failed.current = true;
        toast.show({ id: 'zone-sync', text: accountError(err, ZONE_SAVE_FAILED) });
      })
      .finally(() => {
        busy.current = false;
      });
  }, [session, canSync, server, qc, toast]);
}
