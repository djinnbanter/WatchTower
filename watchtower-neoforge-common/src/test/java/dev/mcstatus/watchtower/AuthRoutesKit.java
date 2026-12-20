package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.auth.FirstPassword;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Real auth services (store, sessions, rate limiter) on a temp folder, plus helpers to sign in over HTTP against a
 * server that already mounts the {@link DashboardAuthHttp} handlers. The 2FA clock is shifted by {@link #advance}
 * so tests can step past the replay guard and the setup expiry without sleeping.
 */
final class AuthRoutesKit {

    record Reply(int code, JsonObject body, String cookie) {
        String error() {
            return body != null && body.has("error") ? body.get("error").getAsString() : null;
        }

        String message() {
            return body != null && body.has("message") ? body.get("message").getAsString() : null;
        }
    }

    static final String OWNER_NAME = "boss";
    static final String OWNER_PASSWORD = "kit-owner-pass-1";

    private static final Gson GSON = new Gson();
    private static final DefaultCodeGenerator GEN = new DefaultCodeGenerator(HashingAlgorithm.SHA1);

    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicLong offsetSeconds = new AtomicLong();
    private final Path server;
    private final int port;

    AuthRoutesKit(Path server, int port) throws Exception {
        this.server = server;
        this.port = port;
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            switch (method.getName()) {
                case "serverDirectory":
                    return server;
                case "logger":
                    return org.slf4j.helpers.NOPLogger.NOP_LOGGER;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "stub server";
                default:
                    break;
            }
            Class<?> type = method.getReturnType();
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0;
            }
            return null;
        };
        ServerContext ctx = (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, handler);
        ModRuntime.set(ctx, null);
        DashboardAuthServices.init(ctx);
        store().setClockForTest(() -> System.currentTimeMillis() / 1000 + offsetSeconds.get());
    }

    void close() {
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    DashboardAuthStore store() {
        return DashboardAuthServices.store();
    }

    void advance(long seconds) {
        offsetSeconds.addAndGet(seconds);
    }

    /** A 2FA code for the store's clock, which {@link #advance} may have moved. */
    String code(String secret) throws Exception {
        return GEN.generate(secret, (System.currentTimeMillis() / 1000 + offsetSeconds.get()) / 30);
    }

    Reply post(String path, String body, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        String set = response.headers().firstValue("Set-Cookie").orElse(null);
        String pair = set == null ? null : set.split(";", 2)[0];
        return new Reply(response.statusCode(), GSON.fromJson(response.body(), JsonObject.class), pair);
    }

    Reply login(String username, String password) throws Exception {
        return post("/api/auth/login", json("username", username, "password", password), null);
    }

    String firstPassword() throws Exception {
        return Files.readAllLines(FirstPassword.path(WatchtowerFiles.root(server))).get(1);
    }

    /** Signs in with the first password and sets the owner's real name and password. */
    void makeOwnerReady() throws Exception {
        Reply first = login("watchtower", firstPassword());
        Reply changed = post("/api/auth/change-password", json("current_password", firstPassword(),
                "new_password", OWNER_PASSWORD, "username", OWNER_NAME), first.cookie());
        if (changed.code() != 200) {
            throw new IllegalStateException("owner setup failed: " + changed.code() + " " + changed.error());
        }
    }

    /** Owner signed in with the real password. */
    Reply ownerSession() throws Exception {
        return login(OWNER_NAME, OWNER_PASSWORD);
    }

    /** Creates an account with the given role (owner must be ready) and signs it in. */
    Reply roleSession(String username, dev.mcstatus.watchtower.core.auth.AccountRole role) throws Exception {
        String password = "role-pass-12345";
        String ownerId = store().findByUsername(OWNER_NAME).id;
        store().createAccount(username, role, ownerId);
        store().setPassword(store().findByUsername(username).id, password.toCharArray());
        return login(username, password);
    }

    /** Turns 2FA on for the owner through the routes and returns the secret. */
    String enableTotp() throws Exception {
        Reply session = ownerSession();
        Reply begun = post("/api/auth/totp/setup", json("current_password", OWNER_PASSWORD), session.cookie());
        if (begun.code() != 200) {
            throw new IllegalStateException("setup failed: " + begun.code() + " " + begun.error());
        }
        String secret = begun.body().get("secret").getAsString();
        Reply confirmed = post("/api/auth/totp/confirm", json("code", code(secret)), session.cookie());
        if (confirmed.code() != 200) {
            throw new IllegalStateException("confirm failed: " + confirmed.code() + " " + confirmed.error());
        }
        advance(60);
        return secret;
    }

    static String json(String... pairs) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            o.addProperty(pairs[i], pairs[i + 1]);
        }
        return GSON.toJson(o);
    }
}
