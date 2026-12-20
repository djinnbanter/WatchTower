package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Compares the {@code Host} header with the names this server answers to and refuses anything else with 421.
 * It guards against DNS rebinding: a page on another site cannot reach the dashboard under its own name.
 * Registered right after {@link AnswerAlwaysFilter} on every context, so it runs before any auth check.
 */
public final class HostAllowFilter extends Filter {

    static final String REFUSAL_BODY = "Unknown host name. Add it to DASHBOARD_ALLOWED_HOSTS in watchtower.conf.";
    static final String CONF_KEY = ConfKeys.DASHBOARD_ALLOWED_HOSTS.name();

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    /** Reads the machine's own names; a seam so each failed lookup can be tested on its own. */
    interface LocalNames {
        String hostName() throws Exception;

        Set<String> addresses() throws Exception;
    }

    private final Set<String> allowed;

    public HostAllowFilter(Set<String> allowed) {
        Set<String> copy = new HashSet<>();
        for (String name : allowed) {
            String clean = canonical(normalize(name));
            if (clean != null) {
                copy.add(clean);
            }
        }
        this.allowed = Set.copyOf(copy);
    }

    Set<String> allowed() {
        return allowed;
    }

    /** Loopback names, the bind host unless it is a wildcard, the machine name and every interface address. */
    static Set<String> defaults(String bindHost) {
        return defaults(bindHost, new LocalNames() {
            @Override
            public String hostName() throws Exception {
                return InetAddress.getLocalHost().getHostName();
            }

            @Override
            public Set<String> addresses() throws Exception {
                return interfaceAddresses();
            }
        }, line -> ModRuntime.logger().warn(line));
    }

    /** The host name and the interface addresses are read apart: one failing must not drop the other. */
    static Set<String> defaults(String bindHost, LocalNames local, Consumer<String> warn) {
        Set<String> names = new HashSet<>(LOOPBACK);
        if (bindHost != null) {
            String bind = normalize(bindHost);
            if (bind != null && !bind.equals("0.0.0.0") && !bind.equals("::") && !bind.equals("[::]")) {
                names.add(bind);
            }
        }
        List<String> failed = new ArrayList<>();
        try {
            names.add(local.hostName());
        } catch (Exception e) {
            failed.add("host name (" + e.getClass().getSimpleName() + ")");
        }
        try {
            names.addAll(local.addresses());
        } catch (Exception e) {
            failed.add("interface addresses (" + e.getClass().getSimpleName() + ")");
        }
        if (!failed.isEmpty()) {
            warn.accept("Dashboard host check: could not read this machine's " + String.join(" and ", failed)
                    + ". Names that could be read are still allowed; add others to "
                    + CONF_KEY + " in watchtower.conf.");
        }
        return names;
    }

    private static Set<String> interfaceAddresses() throws Exception {
        Set<String> names = new HashSet<>();
        var nics = NetworkInterface.getNetworkInterfaces();
        if (nics == null) {
            return names;
        }
        for (NetworkInterface nic : Collections.list(nics)) {
            for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                String text = address.getHostAddress();
                int zone = text.indexOf('%');
                if (zone >= 0) {
                    text = text.substring(0, zone);
                }
                names.add(address instanceof java.net.Inet6Address ? "[" + text + "]" : text);
            }
        }
        return names;
    }

    /** The names in a comma-separated conf value; blanks are dropped. */
    static Set<String> fromConf(String csv) {
        Set<String> names = new HashSet<>();
        if (csv == null) {
            return names;
        }
        for (String part : csv.split(",")) {
            String clean = normalize(part);
            if (clean != null) {
                names.add(clean);
            }
        }
        return names;
    }

    boolean allows(String hostHeader) {
        String name = canonical(normalize(hostHeader));
        return name != null && allowed.contains(name);
    }

    /** Lowercase, port removed (the last colon outside brackets); null when nothing is left. */
    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String host = raw.trim().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            return null;
        }
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            host = close > 0 ? host.substring(0, close + 1) : host;
        } else if (host.indexOf(':') == host.lastIndexOf(':')) {
            int colon = host.lastIndexOf(':');
            if (colon >= 0) {
                host = host.substring(0, colon);
            }
        } else {
            // a bare IPv6 address without brackets and without a port
            host = "[" + host + "]";
        }
        if (host.endsWith(".") && !host.endsWith("]")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.isEmpty() ? null : host;
    }

    private static final java.util.regex.Pattern IPV4 = java.util.regex.Pattern.compile(
            "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
    private static final java.util.regex.Pattern IPV6_CHARS = java.util.regex.Pattern.compile("[0-9a-f:.]+");

    /**
     * IP literals are compared as addresses, so {@code [fe80::1]} equals {@code [fe80:0:0:0:0:0:0:1]}. Only text that
     * is an IP literal is parsed (no letters beyond hex digits), so {@code InetAddress} never does a DNS lookup.
     * Anything else stays the lowercase text.
     */
    private static String canonical(String name) {
        if (name == null) {
            return null;
        }
        String literal = null;
        if (name.startsWith("[") && name.endsWith("]")) {
            String inner = name.substring(1, name.length() - 1);
            int zone = inner.indexOf('%');
            inner = zone >= 0 ? inner.substring(0, zone) : inner;
            if (inner.indexOf(':') >= 0 && IPV6_CHARS.matcher(inner).matches()) {
                literal = inner;
            }
        } else if (IPV4.matcher(name).matches()) {
            // A dotted IPv4 literal is already canonical. It is never parsed, because InetAddress
            // looks up text such as 300.1.1.1 as a name.
            return name;
        }
        if (literal == null) {
            return name;
        }
        try {
            InetAddress parsed = InetAddress.getByName(literal);
            String text = parsed.getHostAddress();
            return parsed instanceof java.net.Inet6Address ? "[" + text + "]" : text;
        } catch (java.net.UnknownHostException e) {
            return name;
        }
    }

    @Override
    public void doFilter(HttpExchange ex, Chain chain) throws IOException {
        if (allows(ex.getRequestHeaders().getFirst("Host"))) {
            chain.doFilter(ex);
            return;
        }
        byte[] body = REFUSAL_BODY.getBytes(StandardCharsets.UTF_8);
        DashboardAuthHttp.applySecurityHeaders(ex.getResponseHeaders());
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(421, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    @Override
    public String description() {
        return "refuse a Host header this server does not answer to";
    }
}
