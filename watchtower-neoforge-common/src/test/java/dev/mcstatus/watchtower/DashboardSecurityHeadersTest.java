package dev.mcstatus.watchtower;

import com.sun.net.httpserver.Headers;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** beta.6 A3: the dashboard's Content-Security-Policy lets https pictures in and nothing else. */
class DashboardSecurityHeadersTest {

    private static List<String> directives() {
        Headers headers = new Headers();
        DashboardAuthHttp.applySecurityHeaders(headers);
        String csp = headers.getFirst("Content-Security-Policy");
        return Arrays.stream(csp.split(";")).map(String::trim).filter(d -> !d.isEmpty()).toList();
    }

    @Test
    void imagesMayComeFromAnyHttpsAddress() {
        assertTrue(directives().contains("img-src 'self' data: https:"), directives().toString());
    }

    @Test
    void scriptsAndEverythingElseStayOnThisServer() {
        List<String> d = directives();
        assertTrue(d.contains("default-src 'self'"), d.toString());
        assertTrue(d.contains("script-src 'self'"), d.toString());
        assertFalse(d.stream().anyMatch(x -> x.startsWith("frame-src")), "no frame-src: embeds never load");
        assertFalse(d.stream().anyMatch(x -> x.startsWith("child-src")), d.toString());
        assertFalse(d.stream().anyMatch(x -> x.contains("http:")), "no plain http source anywhere");
        assertFalse(d.stream().anyMatch(x -> x.startsWith("script-src") && x.contains("https:")), d.toString());
    }

    @Test
    void framingStaysDenied() {
        Headers headers = new Headers();
        DashboardAuthHttp.applySecurityHeaders(headers);
        assertEquals("DENY", headers.getFirst("X-Frame-Options"));
        assertEquals("nosniff", headers.getFirst("X-Content-Type-Options"));
    }
}
