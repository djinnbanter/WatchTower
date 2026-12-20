package dev.mcstatus.watchtower.http;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import dev.mcstatus.watchtower.AnswerAlwaysFilter;
import dev.mcstatus.watchtower.DashboardAudit;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardAuthServices;
import dev.mcstatus.watchtower.HostAllowFilter;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.core.auth.AccountCapabilities;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public final class RequestPolicy {
    private static final Gson GSON = new Gson();

    private RequestPolicy() {
    }

    public static HttpHandler wrap(Route route, Deps deps) {
        Filter host = new HostAllowFilter(deps.allowedHosts());
        Filter answer = new AnswerAlwaysFilter();
        return exchange -> new Filter.Chain(List.of(host, answer), ex -> dispatch(route, deps, ex))
                .doFilter(exchange);
    }

    private static void dispatch(Route route, Deps deps, HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        if (method == null || !route.methods().contains(method.toUpperCase(Locale.ROOT))) {
            ex.getResponseHeaders().set("Allow", route.methods().stream().sorted().collect(Collectors.joining(", ")));
            ErrorBody.send(ex, 405, "method_not_allowed", "Method not allowed");
            return;
        }
        ServerContext server = deps.server() == null ? null : deps.server().get();
        ResponsePaths.bind(server == null ? null : server.serverDirectory());
        try {
            boolean write = isWrite(method);
            if (route.needsServer() && server == null) {
                ErrorBody.send(ex, 503, "not_ready", "Server not ready");
                return;
            }
            Admission admission = admit(route, ex);
            if (admission.rejected()) {
                return;
            }
            SessionManager.SessionState session = admission.session();
            if (session != null) {
                ex.setAttribute("wt.session", session);
            }
            // Before R42, requireApiAuth ran the same-site check, then the read-only check, then the handler's own
            // owner or admin check. Rows that were behind it keep that order.
            boolean gated = write && route.writeChecked() && writeGated(route.access());
            if (gated) {
                if (!sameSite(ex, route.upload())) {
                    ErrorBody.send(ex, 403, "cross_site", RulebookText.say("text.common.refusal_cross_site", RulebookText.values()));
                    return;
                }
                if (session == null || !session.role().canWrite()) {
                    deny(ex, session);
                    ErrorBody.send(ex, 403, "read_only_account",
                            RulebookText.say("text.common.refusal_read_only", RulebookText.values()));
                    return;
                }
            }
            if (!roleAllows(route, session, ex)) {
                return;
            }
            if (write && !gated && route.access() != Access.TOKEN && !sameSite(ex, route.upload())) {
                ErrorBody.send(ex, 403, "cross_site", RulebookText.say("text.common.refusal_cross_site", RulebookText.values()));
                return;
            }
            byte[] body = null;
            JsonObject json = null;
            if (route.bodyCap() > 0) {
                try {
                    body = RequestBodies.read(ex, route.bodyCap());
                } catch (RequestBodies.TooLarge over) {
                    // Answer first, then take the rest of the upload (bounded), so the client sees the 413 instead of a
                    // reset while it is still sending.
                    DashboardAuthHttp.applySecurityHeaders(ex.getResponseHeaders());
                    RequestBodies.sendTooLarge(ex, "application/json; charset=utf-8",
                            ErrorBody.json("too_large", RulebookText.say("text.common.refusal_too_large", RulebookText.values())));
                    return;
                }
                if (route.upload() == Upload.JSON) {
                    json = parseJson(body);
                }
            }
            if (write && route.writeChecked() && writeGated(route.access()) && !route.selfAudited()
                    && session != null && deps.audit() != null) {
                deps.audit().record("api_write", session, DashboardAuthHttp.requestTarget(ex), null,
                        DashboardAuthHttp.clientIp(ex));
            }
            route.handler().handle(new Request(ex, session, body, json, server));
            int status = ex.getResponseCode();
            if (write && route.changesOverview() && status >= 200 && status < 300 && deps.invalidateOverview() != null) {
                deps.invalidateOverview().run();
            }
        } finally {
            ResponsePaths.clear();
        }
    }

    private static JsonObject parseJson(byte[] body) {
        String raw = new String(body, StandardCharsets.UTF_8);
        if (raw.isBlank()) {
            return new JsonObject();
        }
        JsonObject json = GSON.fromJson(raw, JsonObject.class);
        if (json == null) {
            throw new JsonParseException("JSON object required");
        }
        return json;
    }

    private static boolean isWrite(String method) {
        return !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method);
    }

    /** The access levels that sat behind {@code requireApiAuth}: only these get the read-only check and the audit row. */
    private static boolean writeGated(Access access) {
        return access == Access.FULL_SESSION || access == Access.ROLE_ADMIN || access == Access.ROLE_OWNER
                || access == Access.CAPABILITY;
    }

    private static boolean sameSite(HttpExchange ex, Upload upload) {
        return upload == Upload.OCTET_STREAM
                ? DashboardAuthHttp.isSameSiteBinaryWrite(ex)
                : DashboardAuthHttp.isSameSiteWrite(ex);
    }

    private static Admission admit(Route route, HttpExchange ex) throws IOException {
        Access access = route.access();
        if (access == Access.PUBLIC || access == Access.TOKEN) {
            return new Admission(DashboardAuthHttp.resolveSession(ex), false);
        }
        if (DashboardAuthServices.isUnavailable()) {
            ErrorBody.send(ex, 503, "auth_unavailable", DashboardAuthServices.authUnavailableMessage());
            return new Admission(null, true);
        }
        SessionManager.SessionState session = DashboardAuthHttp.resolveSession(ex);
        if (session == null) {
            ErrorBody.send(ex, 401, "unauthorized", "Unauthorized");
            return new Admission(null, true);
        }
        if (access != Access.SIGNED_IN && session.mustChangePassword()) {
            ErrorBody.send(ex, 403, "password_change_required", "Password change required");
            return new Admission(null, true);
        }
        if (access != Access.SIGNED_IN && session.totpRequired() && !session.totpVerified()) {
            ErrorBody.send(ex, 403, "totp_required", RulebookText.say("text.common.refusal_totp_required", RulebookText.values()));
            return new Admission(null, true);
        }
        return new Admission(session, false);
    }

    /** The owner, admin and capability rows. Answers the refusal itself and returns false. */
    private static boolean roleAllows(Route route, SessionManager.SessionState session, HttpExchange ex)
            throws IOException {
        Access access = route.access();
        if (session == null) {
            return true;
        }
        if (access == Access.ROLE_ADMIN && !session.role().canWrite()) {
            deny(ex, session);
            ErrorBody.send(ex, 403, "forbidden", RulebookText.say("text.common.refusal_forbidden", RulebookText.values()));
            return false;
        }
        if (access == Access.ROLE_OWNER && !session.role().canManageAccounts()) {
            deny(ex, session);
            ErrorBody.send(ex, 403, "owner_required", RulebookText.say("text.common.refusal_owner_only", RulebookText.values()));
            return false;
        }
        if (access == Access.CAPABILITY && !capable(session, route.capability())) {
            ErrorBody.send(ex, 403, "capability_required",
                    RulebookText.say("text.common.refusal_capability_required",
                            RulebookText.values("capability", route.capability())),
                    route.capability());
            return false;
        }
        return true;
    }

    private static boolean capable(SessionManager.SessionState session, String capability) {
        DashboardAuthStore store = DashboardAuthServices.store();
        DashboardAuthRecord account = store == null ? null : store.findById(session.accountId());
        return AccountCapabilities.has(account, capability);
    }

    private static void deny(HttpExchange ex, SessionManager.SessionState session) {
        if (session == null || DashboardAuthServices.auditPath() == null) {
            return;
        }
        DashboardAudit.recordDenied(session, DashboardAuthHttp.requestTarget(ex), DashboardAuthHttp.clientIp(ex));
    }

    private record Admission(SessionManager.SessionState session, boolean rejected) {
    }
}
