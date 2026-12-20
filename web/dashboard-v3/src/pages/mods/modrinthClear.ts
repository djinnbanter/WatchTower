/** View helper for the Clear cache button on the Modrinth tab (beta.5 task 2.6). */

export const CLEAR_CONFIRM_TEXT =
  "Clear the Modrinth cache and look every mod up again now? This makes one batch of calls to Modrinth.";

export type ClearCacheView = {
  /** The button is on the page at all. Viewers do not see it. */
  show: boolean;
  disabled: boolean;
  /** Why it is disabled, for the tooltip. */
  title?: string;
};

export function clearCacheView(input: {
  role: string | undefined;
  scanRunning: boolean;
}): ClearCacheView {
  const role = (input.role ?? "").trim().toLowerCase();
  if (role !== "owner" && role !== "admin")
    return { show: false, disabled: true };
  if (input.scanRunning)
    return { show: true, disabled: true, title: "A lookup is running." };
  return { show: true, disabled: false };
}
