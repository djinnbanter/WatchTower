package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ModRuntime;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditLog;
import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.auth.GeneratedCredentials;
import dev.mcstatus.watchtower.core.auth.LoginRateLimiter;
import dev.mcstatus.watchtower.core.auth.PasswordHasher;
import dev.mcstatus.watchtower.core.auth.RecoveryCodeService;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.auth.TotpService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Request;
import dev.samstevens.totp.qr.QrData;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dashboard session auth HTTP handlers and middleware. */
public final class DashboardAuthHttp {
    private static final Gson GSON = new Gson();

    private DashboardAuthHttp() {
    }

    /** Checked against when the name is unknown. Built once, so every unknown name pays for one hash. */
    private static final PasswordHasher.HashRecord DUMMY_HASH =
            PasswordHasher.hashPassword("watchtower-dummy-password".toCharArray());
    private static final java.util.concurrent.atomic.AtomicLong DUMMY_HASH_RUNS =
            new java.util.concurrent.atomic.AtomicLong();

    static long dummyHashRunsForTest() {
        return DUMMY_HASH_RUNS.get();
    }

    /** The one upload route; it takes raw bytes, so it may carry {@code application/octet-stream}. */
    static final String UPLOAD_PATH = "/api/spark/upload";

    /**
     * A browser form on another site cannot set a JSON content type without a preflight, and sends
     * {@code Sec-Fetch-Site} or {@code Origin}. Refuse anything that is not JSON from this same site.
     */
    public static boolean isSameSiteJson(HttpExchange ex) {
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) {
            return false;
        }
        return fromSameSite(ex);
    }

    /** Same-site check for the Spark upload: raw bytes, content type {@code application/octet-stream}. */
    public static boolean isSameSiteUpload(HttpExchange ex) {
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith("application/octet-stream")) {
            return false;
        }
        return fromSameSite(ex);
    }

    /**
     * The gate for every state-changing request. A body must be JSON (or, on the upload route, octet-stream); a
     * request with no body needs no content type, because the Desk sends bodyless POSTs without one. In every case
     * {@code Sec-Fetch-Site} and {@code Origin} must say this site.
     */
    public static boolean isSameSiteWrite(HttpExchange ex) {
        if (!hasBody(ex)) {
            return fromSameSite(ex);
        }
        if (UPLOAD_PATH.equals(ex.getRequestURI().getPath())) {
            return isSameSiteUpload(ex);
        }
        return isSameSiteJson(ex);
    }

    /**
     * The same gate for a route that takes raw bytes: a body must be {@code application/octet-stream}; a request with
     * no body needs no content type. {@code Sec-Fetch-Site} and {@code Origin} must say this site either way.
     */
    public static boolean isSameSiteBinaryWrite(HttpExchange ex) {
        return hasBody(ex) ? isSameSiteUpload(ex) : fromSameSite(ex);
    }

    /** Answers 403 {@code cross_site} and returns true when the request is not from this site. */
    static boolean rejectCrossSite(HttpExchange ex) throws IOException {
        if (isSameSiteWrite(ex)) {
            return false;
        }
        sendJson(ex, 403, errorJson("cross_site", RulebookText.say("text.common.refusal_cross_site", RulebookText.values())));
        return true;
    }

    /** Support bundle and raw logs: admin or owner. Answers 403 {@code forbidden} for a viewer. */
    public static boolean requireAdminOrOwner(HttpExchange ex, SessionManager.SessionState session) throws IOException {
        if (session != null && session.role().canWrite()) {
            return true;
        }
        DashboardAudit.recordDenied(session, requestTarget(ex), clientIp(ex));
        sendJson(ex, 403, errorJson("forbidden", RulebookText.say("text.common.refusal_forbidden", RulebookText.values())));
        return false;
    }

    private static boolean hasBody(HttpExchange ex) {
        return hasBody(ex.getRequestHeaders());
    }

    static boolean hasBody(com.sun.net.httpserver.Headers headers) {
        if (headers.getFirst("Transfer-Encoding") != null) {
            return true;
        }
        String length = headers.getFirst("Content-Length");
        if (length == null) {
            return false;
        }
        try {
            return Long.parseLong(length.trim()) != 0;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    public static boolean fromSameSite(HttpExchange ex) {
        String fetchSite = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (fetchSite != null) {
            return "same-origin".equals(fetchSite) || "none".equals(fetchSite);
        }
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin == null) {
            return true;
        }
        String host = ex.getRequestHeaders().getFirst("Host");
        return host != null && origin.replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://", "").equalsIgnoreCase(host);
    }

    /**
     * Pictures may come from any https address (beta.6): Modrinth mod pages pull images from imgur, GitHub and many
     * other hosts. The Desk shows them only when Modrinth lookup is on. Scripts, frames and everything else stay on
     * this server: no frame-src, so default-src 'self' blocks embedded players.
     */
    public static void applySecurityHeaders(Headers headers) {
        headers.set("X-Frame-Options", "DENY");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy",
                "default-src 'self'; script-src 'self'; "
                        + "img-src 'self' data: https:; "
                        + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
                        + "font-src 'self' https://fonts.gstatic.com");
    }

    public static void handleSession(HttpExchange ex, String hostname) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectWhenAuthUnavailable(ex)) {
            return;
        }
        JsonObject out = buildSessionJson(resolveSession(ex), hostname);
        sendJson(ex, 200, out);
    }

    public static void handleLogin(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        if (rejectWhenAuthUnavailable(ex)) {
            return;
        }
        String ip = clientIp(ex);
        JsonObject body = parseBody(ex);
        String username = text(body, "username");
        String password = text(body, "password");
        boolean remember = body.has("remember") && body.get("remember").getAsBoolean();

        LoginRateLimiter limiter = DashboardAuthServices.rateLimiter();
        FailedLoginAudit failedAudit = DashboardAuthServices.failedLoginAudit();
        if (limiter.isBlocked(ip, username)) {
            // A refused try is still a failed sign-in for the audit count.
            failedAudit.record(ip, username, Instant.now().getEpochSecond());
            sendJson(ex, 429, errorJson("too_many_attempts", "Too many login attempts. Try again later."));
            return;
        }

        DashboardAuthStore store = DashboardAuthServices.store();
        DashboardAuthRecord account = store != null ? store.findByUsername(username) : null;
        if (account == null) {
            // Same work as a real check, so an unknown name answers in the same time as a known one.
            DUMMY_HASH_RUNS.incrementAndGet();
            PasswordHasher.verify(password.toCharArray(), DUMMY_HASH);
        }
        if (account == null || !store.verifyPassword(account.id, password.toCharArray())) {
            limiter.recordFailure(ip, username);
            failedAudit.record(ip, username, Instant.now().getEpochSecond());
            sendJson(ex, 401, errorJson("invalid_credentials", "Invalid username or password"));
            return;
        }
        limiter.recordSuccess(ip, username);

        boolean totpEnabled = store.totpEnabled(account.id);
        boolean mustChange = store.mustChangePassword(account.id);
        AccountRole role = AccountRole.fromWire(account.role);
        long ttl = remember ? SessionManager.REMEMBER_TTL_SECONDS : SessionManager.DEFAULT_TTL_SECONDS;
        SessionManager.SessionState session = DashboardAuthServices.sessions().createSession(
                account.id, account.username, role, mustChange, totpEnabled, !totpEnabled, ttl);
        store.recordLogin(account.id);
        DashboardAudit.record("login_ok", session, null, remember ? "remember=true" : null, ip);
        setSessionCookie(ex, session, remember, secureCookie(ex));
        if (session.isFullyAuthenticated()) {
            OpsPollScheduler.get().refreshSchedule();
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("username", account.username);
        out.addProperty("role", role.wire());
        out.addProperty("must_change_password", mustChange);
        out.addProperty("totp_required", totpEnabled);
        sendJson(ex, 200, out);
    }

    public static void handleTotp(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireSession(ex, true, true);
        if (session == null) {
            return;
        }
        DashboardAuthStore store = DashboardAuthServices.store();
        if (store == null || !store.totpEnabled(session.accountId())) {
            sendJson(ex, 400, errorJson("totp_not_enabled", "2FA is not enabled"));
            return;
        }
        JsonObject body = parseBody(ex);
        String code = text(body, "code");
        boolean recovery = body.has("recovery") && body.get("recovery").getAsBoolean();

        DashboardAuthStore.TotpSignIn outcome =
                store.checkCode(session.sessionId(), session.accountId(), null, code, recovery);
        if (outcome != DashboardAuthStore.TotpSignIn.OK) {
            if (sendCodeRefusal(ex, session, store, outcome)) {
                return;
            }
            sendJson(ex, 401, errorJson("invalid_code", "Invalid authenticator or recovery code"));
            return;
        }
        SessionManager.SessionState updated = DashboardAuthServices.sessions().markTotpVerified(session.sessionId());
        if (updated == null) {
            sendJson(ex, 401, errorJson("session_expired", "Session expired. Sign in again."));
            return;
        }
        if (updated.isFullyAuthenticated()) {
            OpsPollScheduler.get().refreshSchedule();
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("username", updated.username());
        out.addProperty("must_change_password", updated.mustChangePassword());
        sendJson(ex, 200, out);
    }

    /**
     * Audits a refused code check and answers the cases that are the same on every route: a locked account (429)
     * and a revoked session (401). Returns false when the caller still has to answer (wrong code or password).
     */
    private static boolean sendCodeRefusal(HttpExchange ex, SessionManager.SessionState session,
            DashboardAuthStore store, DashboardAuthStore.TotpSignIn outcome) throws IOException {
        boolean locked = outcome == DashboardAuthStore.TotpSignIn.ACCOUNT_LOCKED
                || store.totpLocked(session.accountId());
        DashboardAudit.recordFailed(session, locked ? "2fa_locked" : "2fa_code", clientIp(ex));
        if (outcome == DashboardAuthStore.TotpSignIn.ACCOUNT_LOCKED) {
            sendJson(ex, 429, errorJson("too_many_codes",
                    "Too many codes tried. Wait 15 minutes, then sign in again."));
            return true;
        }
        if (outcome == DashboardAuthStore.TotpSignIn.SESSION_REVOKED) {
            DashboardAuthServices.sessions().revoke(session.sessionId());
            sendJson(ex, 401, errorJson("session_expired", "Session expired. Sign in again."));
            return true;
        }
        return false;
    }

    public static void handleLogout(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = resolveSession(ex);
        if (session != null) {
            DashboardAudit.record("logout", session, null, null, clientIp(ex));
            DashboardAuthServices.sessions().revoke(session.sessionId());
        }
        clearSessionCookie(ex, secureCookie(ex));
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        sendJson(ex, 200, out);
    }

    public static void handleChangePassword(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireSession(ex, true, false);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex);
        String current = text(body, "current_password");
        String newPassword = text(body, "new_password");
        String newUsername = text(body, "username");
        if (newPassword.length() < 8) {
            sendJson(ex, 400, errorJson("weak_password", "Password must be at least 8 characters"));
            return;
        }
        DashboardAuthStore store = DashboardAuthServices.store();
        // A stolen full session must not get endless guesses at the current password: same cap as sign-in.
        LoginRateLimiter limiter = DashboardAuthServices.rateLimiter();
        FailedLoginAudit failedAudit = DashboardAuthServices.failedLoginAudit();
        String ip = clientIp(ex);
        if (limiter.isBlocked(ip, session.username())) {
            failedAudit.record(ip, session.username(), Instant.now().getEpochSecond());
            sendJson(ex, 429, errorJson("too_many_attempts", "Too many login attempts. Try again later."));
            return;
        }
        if (store == null || !store.verifyPassword(session.accountId(), current.toCharArray())) {
            limiter.recordFailure(ip, session.username());
            failedAudit.record(ip, session.username(), Instant.now().getEpochSecond());
            sendJson(ex, 401, errorJson("invalid_password", "Current password is incorrect"));
            return;
        }
        limiter.recordSuccess(ip, session.username());

        boolean mustChange = session.mustChangePassword();
        String resolvedUsername = null;
        if (mustChange) {
            String trimmed = newUsername != null ? newUsername.trim() : "";
            if (trimmed.isEmpty()) {
                sendJson(ex, 400, errorJson("username_required", "Choose a new username"));
                return;
            }
            if (trimmed.equalsIgnoreCase(DashboardAuthRecord.DEFAULT_USERNAME)) {
                sendJson(ex, 400, errorJson("username_default",
                        "Choose a username other than the default (watchtower)"));
                return;
            }
            try {
                store.changeUsername(session.accountId(), trimmed);
                resolvedUsername = trimmed;
            } catch (IllegalArgumentException e) {
                sendJson(ex, 400, errorJson("invalid_username", e.getMessage()));
                return;
            }
        } else if (newUsername != null && !newUsername.isBlank()) {
            try {
                store.changeUsername(session.accountId(), newUsername);
                resolvedUsername = store.findById(session.accountId()).username;
            } catch (IllegalArgumentException e) {
                sendJson(ex, 400, errorJson("invalid_username", e.getMessage()));
                return;
            }
        }

        store.setPassword(session.accountId(), newPassword.toCharArray());
        DashboardAudit.record("password_changed", session, null, null, clientIp(ex));
        // Kill other sessions so a stolen cookie does not survive password rotation
        DashboardAuthServices.sessions().revokeOtherSessions(session.accountId(), session.sessionId());
        SessionManager.SessionState updated = DashboardAuthServices.sessions()
                .markAccountSetup(session.sessionId(), resolvedUsername);
        if (updated != null && updated.isFullyAuthenticated()) {
            // Login could not start the poll: this session was still on the first-password step.
            OpsPollScheduler.get().refreshSchedule();
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        if (updated != null) {
            out.addProperty("username", updated.username());
        } else if (resolvedUsername != null) {
            out.addProperty("username", resolvedUsername);
        }
        sendJson(ex, 200, out);
    }

    public static void handleChangeUsername(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireFullSession(ex);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex);
        String newUsername = text(body, "username");
        try {
            DashboardAuthServices.store().changeUsername(session.accountId(), newUsername);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_username", e.getMessage()));
            return;
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("username", DashboardAuthServices.store().findById(session.accountId()).username);
        sendJson(ex, 200, out);
    }

    public static void handleTotpSetup(HttpExchange ex, String issuer) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireFullSession(ex);
        if (session == null) {
            return;
        }
        DashboardAuthStore store = DashboardAuthServices.store();
        if (store == null) {
            sendJson(ex, 503, errorJson("auth_unavailable", "Sign-in is not available right now"));
            return;
        }
        JsonObject body = parseBody(ex);
        String currentPassword = text(body, "current_password");
        String code = text(body, "code");
        boolean twoFaOn = store.totpEnabled(session.accountId());
        // Blank fields are a form mistake, not a guess: they are not counted.
        if (currentPassword.isEmpty()) {
            sendJson(ex, 403, errorJson("password_required", "Enter your current password."));
            return;
        }
        if (twoFaOn && code.isBlank()) {
            sendJson(ex, 403, errorJson("code_required", "Enter a code from your authenticator app."));
            return;
        }
        // Setting up again must not let a stolen session swap the authenticator: it needs a current code too.
        DashboardAuthStore.TotpSignIn outcome = store.checkCode(
                session.sessionId(), session.accountId(), currentPassword.toCharArray(), code, false);
        if (outcome != DashboardAuthStore.TotpSignIn.OK) {
            if (sendCodeRefusal(ex, session, store, outcome)) {
                return;
            }
            if (outcome == DashboardAuthStore.TotpSignIn.BAD_PASSWORD) {
                sendJson(ex, 403, errorJson("password_required", "Enter your current password."));
            } else if (outcome == DashboardAuthStore.TotpSignIn.CODE_REUSED) {
                sendJson(ex, 403, errorJson("code_reused",
                        "That code was just used. Wait for the next one, then try again."));
            } else {
                sendJson(ex, 403, errorJson("code_required", "Enter a code from your authenticator app."));
            }
            return;
        }
        String secret = store.beginTotpSetup(session.accountId());
        TotpService totp = store.totpService();
        QrData qrData = totp.buildQrData(issuer, session.username(), secret);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("secret", secret);
        out.addProperty("otpauth_uri", qrData.getUri());
        try {
            out.addProperty("qr_data_url", totp.qrPngDataUrl(qrData));
        } catch (Exception e) {
            out.addProperty("qr_data_url", "");
        }
        sendJson(ex, 200, out);
    }

    public static void handleTotpConfirm(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireFullSession(ex);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex);
        String code = text(body, "code");
        try {
            RecoveryCodeService.GeneratedCodes codes =
                    DashboardAuthServices.store().confirmTotpSetup(session.accountId(), code);
            DashboardAudit.record("totp_enabled", session, null, null, clientIp(ex));
            // Pre-2FA sessions elsewhere must not stay fully privileged
            DashboardAuthServices.sessions().revokeOtherSessions(session.accountId(), session.sessionId());
            DashboardAuthServices.sessions().markTotpEnabledVerified(session.sessionId());
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            JsonArray plain = new JsonArray();
            for (String c : codes.plainCodes()) {
                plain.add(c);
            }
            out.add("recovery_codes", plain);
            sendJson(ex, 200, out);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_code", e.getMessage()));
        }
    }

    public static void handleTotpDisable(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireFullSession(ex);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex);
        try {
            DashboardAuthServices.store().disableTotp(
                    session.sessionId(),
                    session.accountId(),
                    text(body, "password").toCharArray(),
                    text(body, "code")
            );
            DashboardAudit.record("totp_disabled", session, null, null, clientIp(ex));
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            sendJson(ex, 200, out);
        } catch (DashboardAuthStore.CodeRefused e) {
            if (!sendCodeRefusal(ex, session, DashboardAuthServices.store(), e.outcome())) {
                sendJson(ex, 400, errorJson("disable_failed", e.getMessage()));
            }
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("disable_failed", e.getMessage()));
        }
    }

    public static void handleRecoveryRegenerate(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireFullSession(ex);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex);
        try {
            RecoveryCodeService.GeneratedCodes codes =
                    DashboardAuthServices.store().regenerateRecoveryCodes(
                            session.sessionId(),
                            session.accountId(),
                            text(body, "password").toCharArray(),
                            text(body, "code")
                    );
            DashboardAudit.record("recovery_codes_regenerated", session, null, null, clientIp(ex));
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            JsonArray plain = new JsonArray();
            for (String c : codes.plainCodes()) {
                plain.add(c);
            }
            out.add("recovery_codes", plain);
            sendJson(ex, 200, out);
        } catch (DashboardAuthStore.CodeRefused e) {
            if (!sendCodeRefusal(ex, session, DashboardAuthServices.store(), e.outcome())) {
                sendJson(ex, 400, errorJson("regenerate_failed", e.getMessage()));
            }
        } catch (Exception e) {
            sendJson(ex, 400, errorJson("regenerate_failed", e.getMessage()));
        }
    }

    /** GET lists accounts; POST creates one. Owner only. */
    public static void handleAccounts(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            handleAccountsList(ex);
            return;
        }
        if ("POST".equalsIgnoreCase(method)) {
            handleAccountCreate(ex);
            return;
        }
        sendText(ex, 405, "Method not allowed");
    }

    private static void handleAccountsList(HttpExchange ex) throws IOException {
        SessionManager.SessionState session = sessionOf(ex);
        if (!requireOwner(ex, session)) {
            return;
        }
        DashboardAuthStore store = DashboardAuthServices.store();
        JsonArray accounts = new JsonArray();
        if (store != null) {
            for (DashboardAuthRecord r : store.accounts()) {
                JsonObject row = new JsonObject();
                row.addProperty("id", r.id);
                row.addProperty("username", r.username);
                row.addProperty("role", AccountRole.fromWire(r.role).wire());
                row.addProperty("disabled", r.disabled);
                row.addProperty("totp_enabled", r.totp_enabled);
                row.addProperty("created_at", r.created_at);
                row.addProperty("last_login_at", r.last_login_at);
                row.addProperty("is_you", session != null && session.accountId().equals(r.id));
                putMinecraftLink(row, r);
                putCapabilities(row, r);
                accounts.add(row);
            }
        }
        JsonObject out = new JsonObject();
        out.add("accounts", accounts);
        sendJson(ex, 200, out);
    }

    private static void handleAccountCreate(HttpExchange ex) throws IOException {
        SessionManager.SessionState session = sessionOf(ex);
        if (!requireOwner(ex, session)) {
            return;
        }
        JsonObject body = parseBody(ex, RequestBodies.JSON);
        String username = text(body, "username");
        String roleRaw = text(body, "role");
        AccountRole role = AccountRole.fromWire(roleRaw);
        try {
            GeneratedCredentials creds = DashboardAuthServices.store()
                    .createAccount(username, role, session.accountId());
            DashboardAuthRecord created = DashboardAuthServices.store().findByUsername(creds.username());
            DashboardAudit.record("account_created", session, creds.username(),
                    "role=" + role.wire(), clientIp(ex));
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            if (created != null) {
                out.addProperty("id", created.id);
            }
            out.addProperty("username", creds.username());
            out.addProperty("role", role.wire());
            out.addProperty("temp_password", creds.password());
            sendJson(ex, 200, out);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_account", e.getMessage()));
        }
    }

    public static void handleAccountUpdate(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        SessionManager.SessionState session = sessionOf(ex);
        if (!requireOwner(ex, session)) {
            return;
        }
        JsonObject body = parseBody(ex, RequestBodies.JSON);
        String id = text(body, "id");
        if (id.isBlank()) {
            sendJson(ex, 400, errorJson("invalid_account", "Missing id"));
            return;
        }
        DashboardAuthStore store = DashboardAuthServices.store();
        DashboardAuthRecord existing = store != null ? store.findById(id) : null;
        if (existing == null) {
            sendJson(ex, 400, errorJson("invalid_account", "Unknown account"));
            return;
        }
        boolean hasRole = body.has("role") && !body.get("role").isJsonNull();
        boolean hasDisabled = body.has("disabled") && !body.get("disabled").isJsonNull();
        boolean hasMinecraft = body.has("minecraft_uuid") || body.has("clear_minecraft");
        boolean hasCapabilities = body.has("capabilities") || body.has("mods_mutate")
                || body.has("mods_disable") || body.has("mods_config")
                || body.has("crashes_review") || body.has("support_compose");
        String ip = clientIp(ex);
        try {
            boolean roleChanged = false;
            boolean newlyDisabled = false;
            boolean capabilitiesChanged = false;
            if (hasRole) {
                AccountRole newRole = AccountRole.fromWire(text(body, "role"));
                AccountRole oldRole = AccountRole.fromWire(existing.role);
                if (newRole != oldRole) {
                    store.setRole(id, newRole);
                    roleChanged = true;
                    DashboardAudit.record("account_role_changed", session, existing.username,
                            oldRole.wire() + " -> " + newRole.wire(), ip);
                }
            }
            if (hasDisabled) {
                boolean disabled = body.get("disabled").getAsBoolean();
                if (disabled != existing.disabled) {
                    store.setDisabled(id, disabled);
                    newlyDisabled = disabled;
                    DashboardAudit.record(disabled ? "account_disabled" : "account_enabled",
                            session, existing.username, null, ip);
                }
            }
            if (hasCapabilities) {
                List<String> caps = resolveCapabilitiesUpdate(body, store.findById(id));
                store.setCapabilities(id, caps);
                capabilitiesChanged = true;
                DashboardAudit.record("account_capabilities_changed", session, existing.username,
                        String.join(",", caps), ip);
            }
            if (hasMinecraft) {
                boolean clear = body.has("clear_minecraft")
                        && !body.get("clear_minecraft").isJsonNull()
                        && body.get("clear_minecraft").getAsBoolean();
                String uuid = text(body, "minecraft_uuid");
                if (clear || uuid.isBlank()) {
                    store.clearMinecraftLink(id);
                    DashboardAudit.record("account_minecraft_unlink", session, existing.username, null, ip);
                } else {
                    String name = text(body, "minecraft_name");
                    store.setMinecraftLink(id, uuid, name);
                    DashboardAudit.record("account_minecraft_link", session, existing.username,
                            name + " " + uuid, ip);
                }
            }
            if (roleChanged || newlyDisabled || capabilitiesChanged) {
                DashboardAuthServices.sessions().revokeForAccount(id);
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            // Echo link fields so the UI can update without waiting on a list refetch.
            DashboardAuthRecord updated = store.findById(id);
            putMinecraftLink(out, updated);
            putCapabilities(out, updated);
            if (!out.has("minecraft_uuid")) {
                out.addProperty("clear_minecraft", true);
            }
            sendJson(ex, 200, out);
        } catch (IllegalStateException e) {
            sendJson(ex, 409, errorJson("last_owner", e.getMessage()));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_account", e.getMessage()));
        } catch (IOException e) {
            ModRuntime.logger().warn("Account save failed: {}", e.toString());
            sendJson(ex, 500, errorJson("save_failed", RulebookText.say("text.common.account_save_failed", RulebookText.values())));
        }
    }

    /** Any fully authenticated user may link/unlink their own Minecraft player. */
    public static void handleMyMinecraftLink(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireSession(ex, false, false);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex, RequestBodies.JSON);
        String ip = clientIp(ex);
        DashboardAuthStore store = DashboardAuthServices.store();
        if (store == null) {
            sendJson(ex, 503, errorJson("auth_unavailable", "Accounts unavailable"));
            return;
        }
        try {
            boolean clear = body.has("clear") && !body.get("clear").isJsonNull()
                    && body.get("clear").getAsBoolean();
            if (clear) {
                store.clearMinecraftLink(session.accountId());
                DashboardAudit.record("account_minecraft_unlink", session, session.username(), null, ip);
            } else {
                String uuid = text(body, "uuid");
                String name = text(body, "name");
                store.setMinecraftLink(session.accountId(), uuid, name);
                DashboardAudit.record("account_minecraft_link", session, session.username(),
                        name + " " + uuid, ip);
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            putMinecraftLink(out, store.findById(session.accountId()));
            sendJson(ex, 200, out);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_minecraft_link", e.getMessage()));
        }
    }

    /** Any fully authenticated user may save their own theme/accent prefs. */
    public static void handleMyAppearance(HttpExchange ex) throws IOException {
        if (!"PUT".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        if (rejectCrossSite(ex)) {
            return;
        }
        SessionManager.SessionState session = requireSession(ex, false, false);
        if (session == null) {
            return;
        }
        JsonObject body = parseBody(ex, RequestBodies.JSON);
        String ip = clientIp(ex);
        DashboardAuthStore store = DashboardAuthServices.store();
        if (store == null) {
            sendJson(ex, 503, errorJson("auth_unavailable", "Accounts unavailable"));
            return;
        }
        try {
            String theme = appearanceText(body, "theme");
            String accent = appearanceText(body, "accent");
            String timezone = appearanceText(body, "timezone");
            // Key absent or blank: leave the zone. Key present as JSON null: clear it (browser default).
            boolean clearZone = body != null && body.has("timezone") && body.get("timezone").isJsonNull();
            String density = appearanceText(body, "density");
            String clock = appearanceText(body, "clock");
            Boolean scanlines = appearanceFlag(body, "scanlines");
            String font = appearanceText(body, "font");
            String spacing = appearanceText(body, "spacing");
            String motion = appearanceText(body, "motion");
            store.updateAppearance(session.accountId(), theme, accent, timezone, clearZone, density, scanlines, clock,
                    font, spacing, motion);
            DashboardAuthRecord account = store.findById(session.accountId());
            DashboardAudit.record("appearance_saved", session, session.username(),
                    appearanceDetail(theme, accent, clearZone ? "timezone cleared" : timezone, density, clock,
                            scanlines == null ? null : (scanlines ? "scanlines on" : "scanlines off"), font, spacing, motion), ip);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            if (account != null) {
                if (account.ui_theme != null) {
                    out.addProperty("ui_theme", account.ui_theme);
                }
                if (account.ui_accent != null) {
                    out.addProperty("ui_accent", account.ui_accent);
                }
                if (account.ui_timezone != null) {
                    out.addProperty("ui_timezone", account.ui_timezone);
                }
                putDisplayPrefs(out, account);
            }
            sendJson(ex, 200, out);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_appearance", e.getMessage()));
        }
    }

    /** A theme, accent or zone must be text. An object or array is a bad value (400), not a crash. */
    private static String appearanceText(JsonObject body, String key) {
        if (body != null && body.has(key) && !body.get(key).isJsonNull() && !body.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException(RulebookText.say("text.common.appearance_bad_value", java.util.Map.of()));
        }
        return text(body, key);
    }

    /** Scanlines must be a JSON true or false. Absent or null leaves the saved value. Anything else is a 400. */
    private static Boolean appearanceFlag(JsonObject body, String key) {
        if (body == null || !body.has(key) || body.get(key).isJsonNull()) {
            return null;
        }
        if (!body.get(key).isJsonPrimitive() || !body.get(key).getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(RulebookText.say("text.common.appearance_bad_flag", java.util.Map.of()));
        }
        return body.get(key).getAsBoolean();
    }

    /**
     * Density, scanlines and clock, like theme and accent: sent only once the account saved them. A client reads a
     * missing key as comfortable, off and 24h.
     */
    private static void putDisplayPrefs(JsonObject out, DashboardAuthRecord account) {
        if (account.ui_density != null && !account.ui_density.isBlank()) {
            out.addProperty("ui_density", account.ui_density);
        }
        if (account.ui_scanlines != null) {
            out.addProperty("ui_scanlines", account.ui_scanlines);
        }
        if (account.ui_clock != null && !account.ui_clock.isBlank()) {
            out.addProperty("ui_clock", account.ui_clock);
        }
        if ("roomy".equals(account.ui_spacing) || "normal".equals(account.ui_spacing)) {
            out.addProperty("ui_spacing", account.ui_spacing);
        }
        if ("reduce".equals(account.ui_motion) || "system".equals(account.ui_motion)) {
            out.addProperty("ui_motion", account.ui_motion);
        }
        // A hand-edited value that is not a known font is left out, so the Desk keeps its default.
        String font = dev.mcstatus.watchtower.core.auth.DashboardAuthStore.knownUiFont(account.ui_font);
        if (font != null) {
            out.addProperty("ui_font", font);
        }
    }

    /** What the audit row shows: only the fields this save sent, as they were sent. */
    private static String appearanceDetail(String theme, String accent, String timezone, String density,
            String clock, String scanlines, String font, String spacing, String motion) {
        java.util.StringJoiner detail = new java.util.StringJoiner("/");
        for (String part : new String[] {theme, accent, timezone, density, clock, scanlines, font, spacing, motion}) {
            if (part != null && !part.isBlank()) {
                detail.add(part.trim());
            }
        }
        return detail.toString();
    }

    private static void putMinecraftLink(JsonObject out, DashboardAuthRecord account) {
        if (account == null) {
            return;
        }
        if (account.minecraft_uuid != null && !account.minecraft_uuid.isBlank()) {
            out.addProperty("minecraft_uuid", account.minecraft_uuid);
            out.addProperty("minecraft_name",
                    account.minecraft_name != null ? account.minecraft_name : "");
        }
    }

    private static void putCapabilities(JsonObject out, DashboardAuthRecord account) {
        JsonArray caps = new JsonArray();
        if (account != null && account.capabilities != null) {
            for (String c : account.capabilities) {
                if (c != null && !c.isBlank()) {
                    caps.add(c);
                }
            }
        }
        // Owner always has mutate; surface it in the convenience flag even when the list is empty.
        if (account != null
                && AccountRole.fromWire(account.role) == AccountRole.OWNER
                && !containsCap(caps, AccountCapabilities.MODS_MUTATE)) {
            // Keep wire list empty for Owner (implicit); only set the boolean.
        }
        out.add("capabilities", caps);
        out.addProperty("can_mutate_mods", AccountCapabilities.canMutateMods(account));
        out.addProperty("can_disable_mods", AccountCapabilities.canDisableMods(account));
        out.addProperty("can_edit_configs", AccountCapabilities.canEditConfigs(account));
        out.addProperty("can_review_crashes", AccountCapabilities.canReviewCrashes(account));
        out.addProperty("can_compose_support", AccountCapabilities.canComposeSupport(account));
    }

    private static boolean containsCap(JsonArray caps, String wanted) {
        for (JsonElement el : caps) {
            if (el.isJsonPrimitive() && wanted.equals(el.getAsString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Accept {@code capabilities:[...]} or per-capability boolean keys ({@code mods_mutate},
     * {@code mods_disable}, etc.). When only booleans are sent, merge onto the existing list.
     */
    private static List<String> resolveCapabilitiesUpdate(JsonObject body, DashboardAuthRecord current) {
        if (body.has("capabilities") && body.get("capabilities").isJsonArray()) {
            List<String> raw = new ArrayList<>();
            for (JsonElement el : body.getAsJsonArray("capabilities")) {
                if (el.isJsonPrimitive()) {
                    raw.add(el.getAsString());
                }
            }
            return AccountCapabilities.normalize(raw);
        }
        List<String> base = new ArrayList<>();
        if (current != null && current.capabilities != null) {
            base.addAll(current.capabilities);
        }
        applyCapabilityBooleanPatch(body, base, "mods_mutate", AccountCapabilities.MODS_MUTATE);
        applyCapabilityBooleanPatch(body, base, "mods_disable", AccountCapabilities.MODS_DISABLE);
        applyCapabilityBooleanPatch(body, base, "mods_config", AccountCapabilities.MODS_CONFIG);
        applyCapabilityBooleanPatch(body, base, "crashes_review", AccountCapabilities.CRASHES_REVIEW);
        applyCapabilityBooleanPatch(body, base, "support_compose", AccountCapabilities.SUPPORT_COMPOSE);
        return AccountCapabilities.normalize(base);
    }

    private static void applyCapabilityBooleanPatch(
            JsonObject body, List<String> base, String key, String capability) {
        if (!body.has(key) || body.get(key).isJsonNull()) {
            return;
        }
        boolean grant = body.get(key).getAsBoolean();
        base.removeIf(c -> capability.equals(c));
        if (grant) {
            base.add(capability);
        }
    }

    public static void handleAccountResetPassword(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        SessionManager.SessionState session = sessionOf(ex);
        if (!requireOwner(ex, session)) {
            return;
        }
        JsonObject body = parseBody(ex, RequestBodies.JSON);
        String id = text(body, "id");
        if (id.isBlank()) {
            sendJson(ex, 400, errorJson("invalid_account", "Missing id"));
            return;
        }
        boolean clear2fa = body.has("clear_2fa") && !body.get("clear_2fa").isJsonNull()
                && body.get("clear_2fa").getAsBoolean();
        try {
            DashboardAuthRecord target = DashboardAuthServices.store().findById(id);
            GeneratedCredentials creds = DashboardAuthServices.store().resetAccountPassword(id, clear2fa);
            DashboardAuthServices.sessions().revokeForAccount(id);
            DashboardAudit.record("account_password_reset", session,
                    target != null ? target.username : id,
                    clear2fa ? "clear_2fa=true" : null, clientIp(ex));
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.addProperty("temp_password", creds.password());
            sendJson(ex, 200, out);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_account", e.getMessage()));
        }
    }

    public static void handleAccountDelete(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        SessionManager.SessionState session = sessionOf(ex);
        if (!requireOwner(ex, session)) {
            return;
        }
        JsonObject body = parseBody(ex, RequestBodies.JSON);
        String id = text(body, "id");
        if (id.isBlank()) {
            sendJson(ex, 400, errorJson("invalid_account", "Missing id"));
            return;
        }
        if (id.equals(session.accountId())) {
            sendJson(ex, 400, errorJson("cannot_delete_self", "You cannot delete your own account"));
            return;
        }
        try {
            DashboardAuthRecord target = DashboardAuthServices.store().findById(id);
            String username = target != null ? target.username : id;
            DashboardAuthServices.store().deleteAccount(id);
            DashboardAuthServices.sessions().revokeForAccount(id);
            DashboardAudit.record("account_deleted", session, username, null, clientIp(ex));
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            sendJson(ex, 200, out);
        } catch (IllegalStateException e) {
            sendJson(ex, 409, errorJson("last_owner", e.getMessage()));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson("invalid_account", e.getMessage()));
        }
    }

    public static void handleAuditLog(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendText(ex, 405, "Method not allowed");
            return;
        }
        SessionManager.SessionState session = sessionOf(ex);
        if (session == null || !session.role().canWrite()) {
            sendReadOnly(ex);
            return;
        }
        int limit = clampInt(parseQueryLimit(ex), 200, 1, AuditLog.MAX_ENTRIES);
        List<AuditEvent> probe = DashboardAuthServices.auditStore().recent(limit + 1);
        boolean truncated = probe.size() > limit;
        List<AuditEvent> entries = truncated ? probe.subList(0, limit) : probe;
        JsonArray arr = new JsonArray();
        for (AuditEvent row : entries) {
            arr.add(GSON.toJsonTree(row));
        }
        JsonObject out = new JsonObject();
        out.add("entries", arr);
        out.addProperty("truncated", truncated);
        out.addProperty("retention_days", AuditLog.RETENTION_DAYS);
        out.addProperty("max_entries", AuditLog.MAX_ENTRIES);
        sendJson(ex, 200, out);
    }

    private static int parseQueryLimit(HttpExchange ex) {
        return QueryParams.intParam(QueryParams.parse(ex), "limit", 200);
    }

    private static int clampInt(int value, int fallback, int min, int max) {
        int v = value > 0 ? value : fallback;
        if (v < min) {
            return min;
        }
        if (v > max) {
            return max;
        }
        return v;
    }

    public static SessionManager.SessionState requireFullSession(HttpExchange ex) throws IOException {
        return requireSession(ex, false, false);
    }

    public static SessionManager.SessionState requireSession(
            HttpExchange ex,
            boolean allowMustChange,
            boolean allowTotpPending
    ) throws IOException {
        if (rejectWhenAuthUnavailable(ex)) {
            return null;
        }
        SessionManager.SessionState session = resolveSession(ex);
        if (session == null) {
            sendJson(ex, 401, errorJson("unauthorized", "Unauthorized"));
            return null;
        }
        if (!allowMustChange && session.mustChangePassword()) {
            sendJson(ex, 403, errorJson("password_change_required", "Password change required"));
            return null;
        }
        if (!allowTotpPending && session.totpRequired() && !session.totpVerified()) {
            sendJson(ex, 403, errorJson("totp_required", RulebookText.say("text.common.refusal_totp_required", RulebookText.values())));
            return null;
        }
        ex.setAttribute("wt.session", session);
        return session;
    }

    /** True when the request carries a valid session that has finished sign-in (no password change or 2FA step pending). */
    public static boolean hasFullSession(HttpExchange ex) {
        SessionManager.SessionState session = resolveSession(ex);
        return session != null
                && !session.mustChangePassword()
                && !(session.totpRequired() && !session.totpVerified());
    }

    public static SessionManager.SessionState sessionOf(HttpExchange ex) {
        Object attr = ex.getAttribute("wt.session");
        return attr instanceof SessionManager.SessionState s ? s : null;
    }

    /** Actor name for state records; falls back to the legacy literal when no session is attached. */
    public static String actorOf(HttpExchange ex) {
        SessionManager.SessionState s = sessionOf(ex);
        return s != null ? s.username() : "dashboard";
    }

    public static void sendReadOnly(HttpExchange ex) throws IOException {
        sendJson(ex, 403, errorJson("read_only_account",
                RulebookText.say("text.common.refusal_read_only", RulebookText.values())));
    }

    public static boolean requireOwner(HttpExchange ex, SessionManager.SessionState session) throws IOException {
        if (session != null && session.role().canManageAccounts()) {
            return true;
        }
        DashboardAudit.recordDenied(session, requestTarget(ex), clientIp(ex));
        sendJson(ex, 403, errorJson("owner_required", "Only an owner can manage accounts"));
        return false;
    }

    public static String requestTarget(HttpExchange ex) {
        return ex.getRequestMethod().toUpperCase(Locale.ROOT) + " " + ex.getRequestURI().getPath();
    }

    public static SessionManager.SessionState resolveSession(HttpExchange ex) {
        if (DashboardAuthServices.sessions() == null) {
            return null;
        }
        String cookie = cookieValue(ex, SessionManager.COOKIE_NAME);
        if (cookie == null) {
            return null;
        }
        return DashboardAuthServices.sessions().resolveCookie(cookie);
    }

    public static JsonObject buildSessionJson(SessionManager.SessionState session, String hostname) {
        DashboardAuthStore store = DashboardAuthServices.store();
        JsonObject out = new JsonObject();
        String bindHost = ModRuntime.config().dashboardBindHost();
        out.addProperty("auth_required", true);
        out.addProperty("dashboard_bind_host", bindHost);
        out.addProperty("bind_exposed", "0.0.0.0".equals(bindHost));
        out.addProperty("security_update", DashboardAuthServices.wasFreshAccountCreated());
        if (session == null) {
            out.addProperty("authenticated", false);
            return out;
        }
        DashboardAuthRecord account = store != null ? store.findById(session.accountId()) : null;
        out.addProperty("authenticated", true);
        out.addProperty("username", session.username());
        out.addProperty("must_change_password", session.mustChangePassword());
        out.addProperty("totp_enabled", account != null && account.totp_enabled);
        out.addProperty("totp_required",
                session.totpRequired() && !session.totpVerified());
        out.addProperty("role", session.role().wire());
        out.addProperty("can_write", session.role().canWrite());
        out.addProperty("can_manage_accounts", session.role().canManageAccounts());
        out.addProperty("fully_authenticated", session.isFullyAuthenticated());
        putMinecraftLink(out, account);
        putCapabilities(out, account);
        if (account != null) {
            if (account.ui_theme != null && !account.ui_theme.isBlank()) {
                out.addProperty("ui_theme", account.ui_theme);
            }
            if (account.ui_accent != null && !account.ui_accent.isBlank()) {
                out.addProperty("ui_accent", account.ui_accent);
            }
            if (account.ui_timezone != null && !account.ui_timezone.isBlank()) {
                out.addProperty("ui_timezone", account.ui_timezone);
            }
            putDisplayPrefs(out, account);
        }
        if (hostname != null) {
            out.addProperty("hostname", hostname);
        }
        return out;
    }

    private static boolean rejectWhenAuthUnavailable(HttpExchange ex) throws IOException {
        if (!DashboardAuthServices.isUnavailable()) {
            return false;
        }
        sendJson(ex, 503, errorJson("auth_unavailable", DashboardAuthServices.authUnavailableMessage()));
        return true;
    }

    public static String cookieValue(HttpExchange ex, String name) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return null;
        }
        String prefix = name + "=";
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith(prefix)) {
                    return trimmed.substring(prefix.length());
                }
            }
        }
        return null;
    }

    public static void setSessionCookie(
            HttpExchange ex,
            SessionManager.SessionState session,
            boolean remember,
            boolean secure
    ) {
        String value = DashboardAuthServices.sessions().cookieValue(session);
        long maxAge = remember ? SessionManager.REMEMBER_TTL_SECONDS : SessionManager.DEFAULT_TTL_SECONDS;
        appendCookie(ex, sessionCookieHeader(value, maxAge, secure));
    }

    public static void clearSessionCookie(HttpExchange ex, boolean secure) {
        appendCookie(ex, SessionManager.COOKIE_NAME + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"
                + (secure ? "; Secure" : ""));
    }

    private static String sessionCookieHeader(String value, long maxAge, boolean secure) {
        return SessionManager.COOKIE_NAME + "=" + value
                + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + maxAge
                + (secure ? "; Secure" : "");
    }

    private static void appendCookie(HttpExchange ex, String cookie) {
        ex.getResponseHeaders().add("Set-Cookie", cookie);
    }

    public static boolean secureCookie(HttpExchange ex) {
        String forwarded = ex.getRequestHeaders().getFirst("X-Forwarded-Proto");
        if (forwarded != null && forwarded.equalsIgnoreCase("https")) {
            return true;
        }
        return ex.getRequestURI().getScheme() != null && ex.getRequestURI().getScheme().equalsIgnoreCase("https");
    }

    public static String clientIp(HttpExchange ex) {
        // Do not trust client-supplied X-Forwarded-For for rate limits / audit —
        // spoofing would bypass login lockout when 8787 is reachable without a stripping proxy.
        if (ex.getRemoteAddress() != null && ex.getRemoteAddress().getAddress() != null) {
            return ex.getRemoteAddress().getAddress().getHostAddress();
        }
        return "unknown";
    }

    private static JsonObject parseBody(HttpExchange ex) throws IOException {
        return parseBody(ex, RequestBodies.AUTH);
    }

    private static JsonObject parseBody(HttpExchange ex, int maxBytes) throws IOException {
        Object held = ex.getAttribute(Request.class.getName());
        if (held instanceof Request req) {
            return jsonBody(new String(req.body(), StandardCharsets.UTF_8));
        }
        return jsonBody(RequestBodies.readString(ex, maxBytes));
    }

    private static JsonObject jsonBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return new JsonObject();
        }
        return GSON.fromJson(raw, JsonObject.class);
    }

    private static String text(JsonObject json, String key) {
        if (json == null || !json.has(key) || json.get(key).isJsonNull()) {
            return "";
        }
        return json.get(key).getAsString();
    }

    private static JsonObject errorJson(String code, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("error", code);
        err.addProperty("message", message);
        return err;
    }

    public static void sendJson(HttpExchange ex, int code, JsonObject json) throws IOException {
        byte[] bytes = GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        applySecurityHeaders(h);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    public static void sendText(HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        applySecurityHeaders(h);
        h.set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
