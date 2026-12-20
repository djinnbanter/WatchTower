package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R52 T2c: only {@code core/net} may build an {@code HttpClient}. Every other main file in core, common, cli and
 * the mods reaches the internet through {@code Outbound}, so no call can skip the Internet use switch.
 */
class OutboundArchTest {

    private static final String HOME = "watchtower-core/dev/mcstatus/watchtower/core/net/";

    /** {@code HttpClient.newBuilder()}, {@code HttpClient.newHttpClient()}, {@code new HttpClient...}, static imports. */
    static final Pattern BUILDS_CLIENT = Pattern.compile(
            "\\bHttpClient\\s*\\.\\s*new\\w*"
                    + "|\\bnew\\s+(?:java\\.net\\.http\\.)?HttpClient\\b"
                    + "|\\bimport\\s+static\\s+java\\.net\\.http\\.HttpClient\\s*\\.\\s*new\\w*"
                    // Other ways out: HttpURLConnection, URL.openStream/openConnection, a raw Socket.
                    + "|\\bHttpURLConnection\\b"
                    + "|\\.\\s*openStream\\s*\\("
                    + "|\\.\\s*openConnection\\s*\\("
                    + "|\\bnew\\s+(?:java\\.net\\.)?Socket\\s*\\("
                    // NIO and TLS sockets, URL#getContent, and ImageIO reading from a URL.
                    + "|\\bSocketChannel\\s*\\.\\s*open\\s*\\("
                    + "|\\bAsynchronousSocketChannel\\b"
                    + "|\\bSSLSocketFactory\\b"
                    + "|\\.\\s*createSocket\\s*\\("
                    + "|\\.\\s*getContent\\s*\\("
                    + "|\\bImageIO\\s*\\.\\s*read\\s*\\(");

    /**
     * Named exceptions, each with its reason. RconClient talks to this server's own RCON port, a local socket
     * the owner configures, not an internet call. Add a file here only with a reason and a reviewer's yes.
     */
    private static final java.util.Set<String> LOCAL_SOCKET_FILES = java.util.Set.of(
            "watchtower-core/dev/mcstatus/watchtower/core/collect/RconClient.java");

    static List<String> scan(String rel, String code) {
        List<String> hits = new ArrayList<>();
        if (rel.startsWith(HOME) || LOCAL_SOCKET_FILES.contains(rel)) {
            return hits;
        }
        Matcher m = BUILDS_CLIENT.matcher(code);
        while (m.find()) {
            hits.add(rel + ":" + ArchSources.lineOf(code, m.start()) + " " + m.group().trim());
        }
        return hits;
    }

    @Test
    void noHttpClientOutsideCoreNet() throws IOException {
        List<String> found = new ArrayList<>();
        for (ArchSources.Source s : ArchSources.all()) {
            found.addAll(scan(s.rel(), s.code()));
        }
        assertTrue(found.isEmpty(), "build no HttpClient here; call Internet.outbound() with a declared call in "
                + "core/net/OutboundCalls:\n  " + String.join("\n  ", found));
    }

    @Test
    void scanBitesOnEveryWayToBuildAClient() {
        assertEquals(1, scan("watchtower-core/dev/x/A.java", "var c = HttpClient.newBuilder().build();").size());
        assertEquals(1, scan("watchtower-neoforge-common/dev/x/B.java", "var c = HttpClient . newHttpClient();").size());
        assertEquals(1, scan("watchtower-cli/dev/x/C.java", "var c = new java.net.http.HttpClient();").size());
        assertEquals(1, scan("watchtower-cli/dev/x/C.java",
                "import static java.net.http.HttpClient.newHttpClient;").size());
    }

    @Test
    void scanBitesOnOtherWaysOut() {
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "HttpURLConnection c = null;").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var in = url.openStream();").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var c = u.openConnection ();").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var s = new Socket(host, 80);").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var s = new java.net.Socket(host, 80);").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var s = SocketChannel.open(addr);").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "AsynchronousSocketChannel a = null;").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var s = SSLSocketFactory.getDefault();").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var s = f.createSocket(host, 443);").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "Object o = url.getContent();").size());
        assertEquals(1, scan("watchtower-core/dev/x/E.java", "var i = ImageIO.read(url);").size());
    }

    @Test
    void scanLeavesCoreNetAndPlainTypeUseAlone() {
        assertEquals(List.of(), scan(HOME + "Outbound.java", "var c = HttpClient.newBuilder().build();"));
        assertEquals(List.of(), scan("watchtower-core/dev/x/D.java",
                "import java.net.http.HttpClient;\nHttpClient.Redirect r = null; HttpClient c;"));
    }
}
