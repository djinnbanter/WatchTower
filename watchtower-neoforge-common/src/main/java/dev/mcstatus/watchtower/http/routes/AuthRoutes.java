package dev.mcstatus.watchtower.http.routes;

import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.RequestBodies;
import dev.mcstatus.watchtower.DashboardAuthHttp;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.util.Set;

public final class AuthRoutes {
    private AuthRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/auth/session", Set.of("GET"), Access.PUBLIC, null, 0, Upload.NONE,
                        false, false, req -> handleSession(deps, req)),
                new Route("/api/auth/login", Set.of("POST"), Access.PUBLIC, null, RequestBodies.AUTH, Upload.JSON,
                        false, false, AuthRoutes::handleLogin),
                new Route("/api/auth/totp", Set.of("POST"), Access.PUBLIC, null, RequestBodies.AUTH, Upload.NONE,
                        false, false, AuthRoutes::handleTotp),
                new Route("/api/auth/logout", Set.of("POST"), Access.PUBLIC, null, 0, Upload.NONE,
                        false, false, AuthRoutes::handleLogout),
                new Route("/api/auth/change-password", Set.of("POST"), Access.PUBLIC, null, RequestBodies.AUTH, Upload.NONE,
                        false, false, AuthRoutes::handleChangePassword),
                new Route("/api/auth/change-username", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.JSON,
                        false, false, false, false, AuthRoutes::handleChangeUsername),
                new Route("/api/auth/totp/setup", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.JSON,
                        false, false, false, false, req -> handleTotpSetup(deps, req)),
                new Route("/api/auth/totp/confirm", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.JSON,
                        false, false, false, false, AuthRoutes::handleTotpConfirm),
                new Route("/api/auth/totp/disable", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.JSON,
                        false, false, false, false, AuthRoutes::handleTotpDisable),
                new Route("/api/auth/recovery/regenerate", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.AUTH, Upload.JSON,
                        false, false, false, false, AuthRoutes::handleRecoveryRegenerate),
                new Route("/api/accounts", Set.of("GET", "POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.JSON,
                        true, false, AuthRoutes::handleAccounts),
                new Route("/api/accounts/update", Set.of("POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.JSON,
                        true, false, AuthRoutes::handleAccountUpdate),
                new Route("/api/accounts/reset-password", Set.of("POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.JSON,
                        true, false, AuthRoutes::handleAccountResetPassword),
                new Route("/api/accounts/delete", Set.of("POST"), Access.ROLE_OWNER, null, RequestBodies.JSON, Upload.JSON,
                        true, false, AuthRoutes::handleAccountDelete),
                new Route("/api/accounts/me/minecraft", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        false, false, false, false, AuthRoutes::handleMyMinecraftLink),
                new Route("/api/accounts/me/appearance", Set.of("PUT"), Access.FULL_SESSION, null, RequestBodies.JSON, Upload.JSON,
                        true, false, false, false, AuthRoutes::handleMyAppearance),
                new Route("/api/audit-log", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, AuthRoutes::handleAuditLog));
    }

    private static HttpExchange open(Request req) {
        req.exchange().setAttribute(Request.class.getName(), req);
        return req.exchange();
    }

    private static ServerContext context(Deps deps) {
        return deps.server() == null ? null : deps.server().get();
    }

    private static void handleSession(Deps deps, Request req) throws IOException {
        DashboardAuthHttp.handleSession(open(req), DashboardHttpServer.resolveHostname(context(deps)));
    }

    private static void handleLogin(Request req) throws IOException {
        DashboardAuthHttp.handleLogin(open(req));
    }

    private static void handleTotp(Request req) throws IOException {
        DashboardAuthHttp.handleTotp(open(req));
    }

    private static void handleLogout(Request req) throws IOException {
        DashboardAuthHttp.handleLogout(open(req));
    }

    private static void handleChangePassword(Request req) throws IOException {
        DashboardAuthHttp.handleChangePassword(open(req));
    }

    private static void handleChangeUsername(Request req) throws IOException {
        DashboardAuthHttp.handleChangeUsername(open(req));
    }

    private static void handleTotpSetup(Deps deps, Request req) throws IOException {
        DashboardAuthHttp.handleTotpSetup(open(req),
                "WatchTower " + DashboardHttpServer.resolveHostname(context(deps)));
    }

    private static void handleTotpConfirm(Request req) throws IOException {
        DashboardAuthHttp.handleTotpConfirm(open(req));
    }

    private static void handleTotpDisable(Request req) throws IOException {
        DashboardAuthHttp.handleTotpDisable(open(req));
    }

    private static void handleRecoveryRegenerate(Request req) throws IOException {
        DashboardAuthHttp.handleRecoveryRegenerate(open(req));
    }

    private static void handleAccounts(Request req) throws IOException {
        DashboardAuthHttp.handleAccounts(open(req));
    }

    private static void handleAccountUpdate(Request req) throws IOException {
        DashboardAuthHttp.handleAccountUpdate(open(req));
    }

    private static void handleAccountResetPassword(Request req) throws IOException {
        DashboardAuthHttp.handleAccountResetPassword(open(req));
    }

    private static void handleAccountDelete(Request req) throws IOException {
        DashboardAuthHttp.handleAccountDelete(open(req));
    }

    private static void handleMyMinecraftLink(Request req) throws IOException {
        // Self-service: viewers may link their own skin (bypass write gate).
        DashboardAuthHttp.handleMyMinecraftLink(open(req));
    }

    private static void handleMyAppearance(Request req) throws IOException {
        // Self-service: any signed-in role may sync their own theme/accent.
        DashboardAuthHttp.handleMyAppearance(open(req));
    }

    private static void handleAuditLog(Request req) throws IOException {
        DashboardAuthHttp.handleAuditLog(open(req));
    }
}
