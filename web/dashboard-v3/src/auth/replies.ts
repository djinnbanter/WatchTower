/** Replies of the account routes Task 6 calls. Kept apart from types.ts, which holds the sign-in types. */
/** POST /api/auth/totp/setup (DashboardAuthHttp.java:487-494). `qr_data_url` is the ready PNG drawn as the QR; `otpauth_uri` is not read. */
export type TotpSetupReply = { ok: true; secret: string; otpauth_uri?: string; qr_data_url?: string };
/** POST /api/auth/totp/confirm (DashboardAuthHttp.java:520-526). Shown once. */
export type TotpConfirmReply = { ok: true; recovery_codes: string[] };
/** PUT /api/accounts/me/appearance (DashboardAuthHttp.java:846-855): a field is present only while it is set. */
export type AppearanceReply = {
  ok: true;
  ui_theme?: string;
  ui_accent?: string;
  ui_font?: string;
  ui_timezone?: string;
  ui_spacing?: string;
  ui_motion?: string;
  ui_density?: string;
};
/** POST /api/accounts/me/minecraft (DashboardAuthHttp.java:795-803): the link is present only while one exists. */
export type MinecraftReply = { ok: true; minecraft_uuid?: string; minecraft_name?: string };
