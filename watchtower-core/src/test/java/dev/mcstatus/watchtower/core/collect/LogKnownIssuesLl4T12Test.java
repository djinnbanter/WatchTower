package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * LL4 task 12: log-only problems with no crash report. Each item fires on its own line and not on a near miss.
 * Round 1: the rows count only inside a WARN or ERROR record that is not chat, and the reviewer's inputs are cases.
 */
class LogKnownIssuesLl4T12Test {

    private static final String WARN = "[12:00:00] [Server thread/WARN] [net.minecraft.server.Foo/]: ";
    private static final String ERROR = "[12:00:00] [Server thread/ERROR] [net.minecraft.server.Foo/]: ";
    private static final String INFO = "[12:00:00] [Server thread/INFO] [net.minecraft.server.Foo/]: ";

    private static List<String> ids(String... lines) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(Set.of());
        List<LogKnownIssues.Hit> hits = new ArrayList<>();
        for (String l : lines) {
            hits.addAll(scan.line(l));
        }
        hits.addAll(scan.finish());
        return hits.stream().map(LogKnownIssues.Hit::id).toList();
    }

    @Test
    void dataFileCorruptNeedsTheNbtFrame() {
        String zip = "java.util.zip.ZipException: Not in GZIP format";
        String frame = "\tat net.minecraft.nbt.NbtIo.readCompressed(NbtIo.java:40)";
        assertEquals(List.of("data-file-corrupt"), ids(WARN + zip, frame));
        // A GZIP line from an update checker, with no NbtIo frame, is not a damaged data file.
        assertFalse(ids(WARN + zip, "\tat com.example.UpdateChecker.fetch(UpdateChecker.java:9)").contains("data-file-corrupt"));
        // A skin download that ends early is not a data file (review B2: the ZLIB branch is gone).
        assertFalse(ids(WARN + "java.io.EOFException: Unexpected end of ZLIB input stream", frame).contains("data-file-corrupt"));
    }

    @Test
    void portInUse() {
        assertEquals(List.of("port-in-use"), ids(ERROR + "**** FAILED TO BIND TO PORT!"));
        assertFalse(ids(INFO + "Query running on 0.0.0.0:25565").contains("port-in-use"));
        assertFalse(ids("[12:00:00] [Netty/WARN]: Connection reset by peer").contains("port-in-use"));
        assertFalse(ids("[12:00:00] [Dynmap/WARN]: Address already in use for the web map").contains("port-in-use"));
        // A player cannot start the row by typing it in chat.
        assertFalse(ids("[12:00:00] [Server thread/INFO]: <Alex> **** FAILED TO BIND TO PORT").contains("port-in-use"));
    }

    @Test
    void missingSystemLibraryNeedsAnUncaughtThrow() {
        String line = "Exception in thread \"main\" java.lang.UnsatisfiedLinkError: /opt/jre/lib/libawt_xawt.so: "
                + "libXrender.so.1: cannot open shared object file: No such file or directory";
        assertEquals(List.of("missing-system-library"), ids(ERROR + line));
        // An optional library that Java fell back from is not a failure.
        assertFalse(ids(INFO + line).contains("missing-system-library"));
        assertFalse(ids(WARN + "Could not load libXrender.so.1: cannot open shared object file, falling back").contains("missing-system-library"));
    }

    @Test
    void glibcTooOld() {
        String line = "Exception in thread \"Server thread\" java.lang.UnsatisfiedLinkError: /tmp/lib.so: "
                + "/lib64/libc.so.6: version `GLIBC_2.34' not found (required by /tmp/lib.so)";
        assertEquals(List.of("glibc-too-old"), ids(ERROR + line));
        assertFalse(ids(INFO + line).contains("glibc-too-old"));
        assertFalse(ids(INFO + "glibc 2.31 detected").contains("glibc-too-old"));
    }

    @Test
    void proxyForwardingSecret() {
        assertEquals(List.of("proxy-forwarding"), ids(WARN + "Invalid forwarding information received"));
        // A debug line and a chat line do not count.
        assertFalse(ids("[12:00:00] [Server thread/DEBUG] [x/]: Invalid forwarding information received").contains("proxy-forwarding"));
        assertFalse(ids("[12:00:00] [Server thread/INFO]: <Alex> Invalid forwarding information received").contains("proxy-forwarding"));
        assertFalse(ids(INFO + "Forwarding is enabled for the proxy").contains("proxy-forwarding"));
    }

    @Test
    void javaVersionTooOld() {
        String line = "java.lang.UnsupportedClassVersionError: com/example/Main has been compiled by a more recent version "
                + "of the Java Runtime (class file version 65.0)";
        assertEquals(List.of("java-version"), ids(ERROR + line));
        assertFalse(ids(INFO + line).contains("java-version"));
        // The harmless mixin warning is not a failure to load.
        assertFalse(ids("[12:00:00] [main/WARN]: Unsupported class file major version 65").contains("java-version"));
    }

    @Test
    void jdbcDriverMissing() {
        assertEquals(List.of("jdbc-driver-missing"), ids(ERROR + "java.sql.SQLException: No suitable driver found for jdbc:mysql://localhost/db"));
        assertFalse(ids(INFO + "Opened jdbc connection pool").contains("jdbc-driver-missing"));
    }

    @Test
    void metaspaceContinuationFollowsItsRecord() {
        String oom = "\tjava.lang.OutOfMemoryError: Metaspace";
        // A continuation line of an ERROR record counts; one after an INFO record does not.
        assertEquals(List.of("oom-metaspace"), ids(ERROR + "Unhandled exception", oom));
        assertFalse(ids(INFO + "Something", oom).contains("oom-metaspace"));
    }

    @Test
    void relayedChatLinesDoNotFire() {
        // Round 2 (review N2): a chat relay with a prefix, a long name, or no angle brackets.
        assertFalse(ids("[12:00:00] [Server thread/WARN]: [Discord] <Bob> **** FAILED TO BIND TO PORT!").contains("port-in-use"));
        assertFalse(ids("[12:00:00] [Server thread/WARN]: <[Admin] Bob> java.lang.OutOfMemoryError: Metaspace").contains("oom-metaspace"));
        assertFalse(ids("[12:00:00] [DiscordBridge/WARN]: Bob: java.lang.OutOfMemoryError: Metaspace").contains("oom-metaspace"));
        assertFalse(ids("[12:00:00] [DiscordBridge/WARN]: Bob: **** FAILED TO BIND TO PORT!").contains("port-in-use"));
    }

    @Test
    void connectorRowNamesTheJar() {
        String line = "[12:00:00] [main/WARN] [cpw.mods.modlauncher.JarTransformInstance/]: Encountered error while transforming jar file "
                + "/srv/mods/example-mod-1.0.jar";
        assertEquals(List.of("connector-transform-failed"), ids(line));
    }
}
