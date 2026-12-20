/**
 * Calls for the Accounts list. Every route is owner only (DashboardAuthHttp.requireOwner :1124). Replies are typed by
 * hand from the Java handlers: GET /api/accounts is shaped (WireAccounts), the writes are not.
 *   create  {ok, id?, username, role, temp_password}  DashboardAuthHttp.java:658-664
 *   update  {ok, minecraft_*?, capabilities, can_*, clear_minecraft?}   :749-762
 *   reset   {ok, temp_password}                        :979-984
 *   delete  {ok}                                       :1012-1014
 * These are plain functions, not mutations: a temporary password is in the reply, and a mutation would keep it in the
 * query client's cache. The panel reads it once into component state and drops it on Done.
 */
import { getJson, postJson } from '../../api/client';
import type { WireAccounts } from '../../api/wire.gen';
import type { Role } from './accountsView';

export type CreateReply = { ok: true; id?: string; username: string; role: Role; temp_password: string };
export type ResetReply = { ok: true; temp_password: string };

export const fetchAccounts = (): Promise<WireAccounts> => getJson<WireAccounts>('/api/accounts');
export const createAccount = (body: { username: string; role: Role }): Promise<CreateReply> => postJson<CreateReply>('/api/accounts', body);
export const updateAccount = (body: Record<string, unknown>): Promise<{ ok: true }> => postJson<{ ok: true }>('/api/accounts/update', body);
export const resetAccountPassword = (body: { id: string; clear_2fa?: true }): Promise<ResetReply> => postJson<ResetReply>('/api/accounts/reset-password', body);
export const deleteAccount = (body: { id: string }): Promise<{ ok: true }> => postJson<{ ok: true }>('/api/accounts/delete', body);
