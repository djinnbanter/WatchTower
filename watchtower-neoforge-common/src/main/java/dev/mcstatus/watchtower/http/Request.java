package dev.mcstatus.watchtower.http;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.QueryParams;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.util.Map;

public final class Request {
    private final HttpExchange exchange;
    private final SessionManager.SessionState session;
    private final byte[] body;
    private final JsonObject json;
    private final ServerContext server;

    Request(HttpExchange exchange, SessionManager.SessionState session, byte[] body, JsonObject json,
            ServerContext server) {
        this.exchange = exchange;
        this.session = session;
        this.body = body;
        this.json = json;
        this.server = server;
    }

    public HttpExchange exchange() {
        return exchange;
    }

    public SessionManager.SessionState session() {
        return session;
    }

    public AccountRole role() {
        return session == null ? null : session.role();
    }

    public Map<String, String> query() {
        return QueryParams.parse(exchange);
    }

    public byte[] body() {
        return body == null ? new byte[0] : body;
    }

    public JsonObject json() {
        return json == null ? new JsonObject() : json;
    }

    public ServerContext server() {
        return server;
    }
}
