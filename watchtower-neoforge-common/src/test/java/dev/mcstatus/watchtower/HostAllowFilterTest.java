package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Host check: only names the server knows may reach any dashboard route, static files included. */
class HostAllowFilterTest {

    private static HostAllowFilter filter() {
        return new HostAllowFilter(HostAllowFilter.defaults("0.0.0.0"));
    }

    @Test
    void localhostAllowed() {
        assertTrue(filter().allows("localhost"));
        assertTrue(filter().allows("127.0.0.1"));
        assertTrue(filter().allows("127.0.0.1:8787"));
    }

    @Test
    void hostWithPortAndCase() {
        assertTrue(filter().allows("LocalHost:8787"));
    }

    @Test
    void ipv6LoopbackAllowed() {
        assertTrue(filter().allows("[::1]:8787"));
        assertTrue(filter().allows("[::1]"));
    }

    @Test
    void unknownHostRefused() {
        assertFalse(filter().allows("evil.example"));
        assertFalse(filter().allows("evil.example:8787"));
    }

    @Test
    void missingHostRefused() {
        assertFalse(filter().allows(null));
        assertFalse(filter().allows(""));
    }

    @Test
    void allowedHostsConfAccepted() {
        Set<String> allowed = HostAllowFilter.defaults("0.0.0.0");
        allowed.addAll(HostAllowFilter.fromConf("watch.example.com, Other.Example.com"));
        HostAllowFilter withConf = new HostAllowFilter(allowed);
        assertTrue(withConf.allows("watch.example.com"));
        assertTrue(withConf.allows("watch.example.com:443"));
        assertTrue(withConf.allows("other.example.com"));
        assertFalse(filter().allows("watch.example.com"));
    }

    @Test
    void bindHostAllowedUnlessWildcard() {
        assertTrue(HostAllowFilter.defaults("192.0.2.7").contains("192.0.2.7"));
        assertFalse(HostAllowFilter.defaults("0.0.0.0").contains("0.0.0.0"));
        assertFalse(HostAllowFilter.defaults("::").contains("::"));
    }

    /** A seam that reads nothing wrong: the host name and the interface addresses given, or an exception per part. */
    private static HostAllowFilter.LocalNames local(String hostName, Set<String> addresses) {
        return new HostAllowFilter.LocalNames() {
            @Override
            public String hostName() throws Exception {
                if (hostName == null) {
                    throw new java.net.UnknownHostException("no resolver");
                }
                return hostName;
            }

            @Override
            public Set<String> addresses() throws Exception {
                if (addresses == null) {
                    throw new java.net.SocketException("no interfaces");
                }
                return addresses;
            }
        };
    }

    @Test
    void failedLookupFallsBackToLoopbackAndWarnsOnce() {
        List<String> warnings = new ArrayList<>();
        Set<String> names = HostAllowFilter.defaults("0.0.0.0", local(null, null), warnings::add);
        assertTrue(names.containsAll(Set.of("localhost", "127.0.0.1", "[::1]")));
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void failedHostNameLookupKeepsTheInterfaceAddresses() {
        List<String> warnings = new ArrayList<>();
        HostAllowFilter filter = new HostAllowFilter(HostAllowFilter.defaults("0.0.0.0",
                local(null, Set.of("192.168.1.9")), warnings::add));
        assertTrue(filter.allows("192.168.1.9:8787"));
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void failedInterfaceLookupKeepsTheHostName() {
        List<String> warnings = new ArrayList<>();
        HostAllowFilter filter = new HostAllowFilter(HostAllowFilter.defaults("0.0.0.0",
                local("Mc-Box", null), warnings::add));
        assertTrue(filter.allows("mc-box:8787"));
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void trailingDotIsIgnored() {
        assertTrue(filter().allows("localhost."));
        assertTrue(filter().allows("localhost.:8787"));
        HostAllowFilter named = new HostAllowFilter(Set.of("watch.example.com"));
        assertTrue(named.allows("watch.example.com."));
        assertTrue(new HostAllowFilter(HostAllowFilter.fromConf("watch.example.com.")).allows("watch.example.com"));
        assertFalse(filter().allows("."));
    }

    @Test
    void ipv6LiteralsMatchAsAddressesNotText() {
        HostAllowFilter lan = new HostAllowFilter(Set.of("[fe80:0:0:0:abcd:0:0:1]", "[2001:db8:0:0:0:0:0:5]"));
        assertTrue(lan.allows("[fe80::abcd:0:0:1]:8787"));
        assertTrue(lan.allows("[FE80::ABCD:0:0:1]"));
        assertTrue(lan.allows("[2001:db8::5]"));
        assertFalse(lan.allows("[2001:db8::6]"));
        // a compressed entry in the conf matches the expanded header too
        HostAllowFilter fromConf = new HostAllowFilter(HostAllowFilter.fromConf("[2001:db8::5]"));
        assertTrue(fromConf.allows("[2001:db8:0:0:0:0:0:5]:80"));
    }

    @Test
    void namesStayPlainTextAndNeverTriggerALookup() {
        HostAllowFilter named = new HostAllowFilter(Set.of("localhost", "Example.COM"));
        assertTrue(named.allows("example.com"));
        assertFalse(named.allows("127.0.0.1"));
        assertFalse(named.allows("not-a-real-name.invalid"));
    }

    @Test
    void ipv4LookalikesAreTextNotAddresses() {
        HostAllowFilter lan = new HostAllowFilter(Set.of("10.9.9.9", "127.0.0.1"));
        assertTrue(lan.allows("127.0.0.1:8787"));
        assertTrue(lan.allows("10.9.9.9"));
        // out-of-range or zero-padded dotted text is never parsed (InetAddress would look it up as a name)
        assertFalse(lan.allows("300.1.1.1"));
        assertFalse(lan.allows("08.1.1.1"));
        assertFalse(lan.allows("010.9.9.9"));
    }

    @Test
    void bareIpv6WithoutBracketsIsRead() {
        assertTrue(filter().allows("::1"));
        assertTrue(filter().allows("0:0:0:0:0:0:0:1"));
        assertTrue(filter().allows("[0:0:0:0:0:0:0:1]:8787"));
        assertFalse(filter().allows("::2"));
    }

    @Test
    void unknownHostGets421() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", ex -> {
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        }).getFilters().add(filter());
        http.start();
        try {
            int port = http.getAddress().getPort();
            List<String> refused = raw(port, "evil.example");
            assertTrue(refused.get(0).startsWith("HTTP/1.1 421"), refused.get(0));
            assertEquals("Unknown host name. Add it to DASHBOARD_ALLOWED_HOSTS in watchtower.conf.", refused.get(1));
            List<String> good = raw(port, "127.0.0.1:" + port);
            assertEquals("HTTP/1.1 200 OK", good.get(0));
        } finally {
            http.stop(0);
        }
    }

    @Test
    void absoluteFormRequestLineIsJudgedByTheHostHeaderOnly() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", ex -> {
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        }).getFilters().add(filter());
        http.start();
        try {
            int port = http.getAddress().getPort();
            String good = "127.0.0.1:" + port;
            assertEquals("HTTP/1.1 200 OK", raw(port, "http://" + good + "/", good).get(0));
            assertEquals("HTTP/1.1 200 OK", raw(port, "http://elsewhere.example/", good).get(0));
            assertTrue(raw(port, "http://" + good + "/", "evil.example").get(0).startsWith("HTTP/1.1 421"));
        } finally {
            http.stop(0);
        }
    }

    /** First status line plus the body, over a raw socket (HttpClient will not set Host). */
    private static List<String> raw(int port, String host) throws IOException {
        return raw(port, "/", host);
    }

    private static List<String> raw(int port, String target, String host) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.getOutputStream().write(("GET " + target + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String status = in.readLine();
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                // skip headers
            }
            String body = in.lines().collect(Collectors.joining("\n"));
            return List.of(status, body);
        }
    }

    @Test
    void hostThenAnswerAlwaysOnTheOneRegistrationPath() throws Exception {
        String server = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java"));
        assertEquals(0, count(server, "server.createContext("), server);
        assertFalse(server.contains("private HttpContext ctx("), server);

        String table = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/dev/mcstatus/watchtower/http/RouteTable.java"));
        assertEquals(1, count(table, "server.createContext("), table);

        String policy = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/dev/mcstatus/watchtower/http/RequestPolicy.java"));
        int wrap = policy.indexOf("public static HttpHandler wrap(");
        assertTrue(wrap >= 0, "RequestPolicy.wrap missing");
        int end = policy.indexOf("\n    }", wrap);
        assertTrue(end > wrap, policy.substring(wrap, Math.min(policy.length(), wrap + 500)));
        String body = policy.substring(wrap, end);
        assertTrue(body.contains("List.of(host, answer)"), body);
        int host = body.indexOf("new HostAllowFilter");
        int answer = body.indexOf("new AnswerAlwaysFilter");
        assertTrue(host >= 0 && answer > host, body);
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            n++;
        }
        return n;
    }
}
