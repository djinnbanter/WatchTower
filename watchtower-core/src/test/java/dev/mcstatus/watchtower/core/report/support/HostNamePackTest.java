package dev.mcstatus.watchtower.core.report.support;

import dev.mcstatus.watchtower.core.report.RedactionReport;
import dev.mcstatus.watchtower.core.report.SupportSourcesTestAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The machine host name is [HOST] in a support pack (maintainer, 24 Nov), and only there. */
class HostNamePackTest {

    private static final String HOST = "ZEPHYR-PC7";

    @TempDir
    Path temp;

    private String pack(String hostname) throws Exception {
        Path serverDir = temp.resolve("server");
        Path watchtower = serverDir.resolve("watchtower");
        Files.createDirectories(watchtower);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(serverDir.resolve("logs/latest.log"),
                "[10:00:00] [main/INFO]: Running on " + HOST + " as pc\n"
                        + "[10:00:01] [main/INFO]: JVM args -Dcomputername=" + HOST + " -Xmx4G\n", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("ops-cache.json"), "{\"schema_version\":3,\"activity\":{\"events\":[]},"
                + "\"issues_live\":[],\"crashes\":{\"entries\":[],\"unreviewed\":0},"
                + "\"meta\":{\"hostname\":\"" + HOST + "\"}}", StandardCharsets.UTF_8);
        Files.writeString(watchtower.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        SupportComposeOptions opts = SupportComposeOptions.quickDefaults().toBuilder().build();
        SupportComposer.ComposeResult result = SupportComposer.compose(new SupportComposer.ComposeRequest(
                watchtower, serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                hostname, "neoforge", "none", true, 15, opts, null, null, "1.2.0", "1.21.1", null));
        StringBuilder all = new StringBuilder();
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                all.append("== ").append(e.getName()).append('\n')
                        .append(new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8)).append('\n');
            }
        }
        return all.toString();
    }

    @Test
    void hostNameIsInNoZipEntry() throws Exception {
        String all = pack(HOST);
        assertFalse(all.toLowerCase().contains(HOST.toLowerCase()), "host name leaked into the pack");
        assertTrue(all.contains("[HOST]"));
        assertTrue(all.contains("host_name"), "redaction summary lists the count");
    }

    @Test
    void localhostIsLeftAlone() throws Exception {
        String all = pack("localhost");
        assertTrue(all.contains("localhost"));
    }

    private static String rep(PlayerTokens t, String s) {
        return t.replaceNames(s, RedactionReport.Counter.NONE);
    }

    private static PlayerTokens host(String h) {
        PlayerTokens t = PlayerTokens.keepNames();
        t.hostName(h);
        return t;
    }

    @Test
    void wholeTokenOnly() {
        PlayerTokens t = host("Zephyr7");
        assertEquals("on [HOST] and [HOST].lan and [HOST]:25565", rep(t, "on zephyr7 and ZEPHYR7.lan and Zephyr7:25565"));
        assertEquals("zephyr70 xzephyr7 a-zephyr7 zephyr7_b", rep(t, "zephyr70 xzephyr7 a-zephyr7 zephyr7_b"));
    }

    @Test
    void commonWordsShortNamesIpsAndEmptyAreIgnored() {
        for (String h : new String[] {"server", "Localhost", "minecraft", "container", "mc", "ab", "", "  ", null,
                "192.168.1.5", "::1", "unknown"}) {
            assertEquals("the server on localhost 192.168.1.5 ab mc", rep(host(h), "the server on localhost 192.168.1.5 ab mc"));
        }
    }

    @Test
    void aHostNameThatIsAnInstalledModIdIsNotReplaced() {
        PlayerTokens t = PlayerTokens.keepNames();
        t.hostName("create");
        t.protectModIds(java.util.List.of("create"));
        assertEquals("mod create failed", rep(t, "mod create failed"));
        PlayerTokens early = PlayerTokens.keepNames();
        early.protectModIds(java.util.List.of("create"));
        early.hostName("create");
        assertEquals("mod create failed", rep(early, "mod create failed"));
    }

    @Test
    void commonPathWordsAreNotHostNames() {
        for (String h : new String[] {"srv", "data", "home", "opt", "var", "mnt", "root", "user", "users"}) {
            assertEquals("path /" + h + "/x", rep(host(h), "path /" + h + "/x"), h);
        }
    }

    @Test
    void countsUnderHostName() {
        java.util.Map<String, Integer> hits = new java.util.HashMap<>();
        host("Zephyr7").replaceNames("zephyr7 zephyr7", (k, n) -> hits.merge(k, n, Integer::sum));
        assertEquals(2, hits.get(RedactionReport.RULE_HOST_NAME));
    }
}
