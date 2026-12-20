package dev.mcstatus.watchtower.core.collect.mods;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class RemoteJarTomlTest {

    private static final String SAMPLE_TOML = """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="supplementaries"
            version="1.21.1-4.1.7"
            displayName="Supplementaries"
            [[dependencies.supplementaries]]
            modId="moonlight"
            type="required"
            versionRange="[1.21.1-3.9.0,)"
            """;

    private static final String NESTED_TOML = """
            [[mods]]
            modId="flywheel"
            version="1.0.1"
            displayName="Flywheel"
            """;

    @Test
    void rangeServerReadsTomlFetchingFarLessThanFullJarAndWritesNothingToMods(@TempDir Path dir) throws Exception {
        byte[] jar = buildPaddedJar(SAMPLE_TOML, null, 240_000);
        AtomicLong bytesSent = new AtomicLong();
        Path modsDir = dir.resolve("mods");
        Files.createDirectories(modsDir);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/mod.jar", ex -> {
                String range = ex.getRequestHeaders().getFirst("Range");
                if (range == null || !range.startsWith("bytes=")) {
                    bytesSent.addAndGet(jar.length);
                    ex.sendResponseHeaders(200, jar.length);
                    ex.getResponseBody().write(jar);
                    ex.close();
                    return;
                }
                long[] slice = resolveRange(range.substring(6), jar.length);
                int start = (int) slice[0];
                int end = (int) slice[1];
                int len = end - start + 1;
                ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + jar.length);
                bytesSent.addAndGet(len);
                ex.sendResponseHeaders(206, len);
                ex.getResponseBody().write(jar, start, len);
                ex.close();
            });
            server.start();

            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mod.jar");
            Optional<String> read = RemoteJarToml.read(uri, HttpClient.newHttpClient());
            assertTrue(read.isPresent(), "should read neoforge.mods.toml via Range");
            assertTrue(read.get().contains("modId=\"moonlight\""));
            assertTrue(bytesSent.get() < jar.length / 2,
                    "expected far fewer bytes than jar (" + bytesSent.get() + " vs " + jar.length + ")");
            try (var s = Files.list(modsDir)) {
                assertEquals(0, s.count(), "mods/ must remain untouched");
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fallsBackToFullDownloadWhenServerIgnoresRange() throws Exception {
        byte[] jar = buildPaddedJar(SAMPLE_TOML, null, 20_000);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/mod.jar", ex -> {
                ex.sendResponseHeaders(200, jar.length);
                ex.getResponseBody().write(jar);
                ex.close();
            });
            server.start();
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mod.jar");
            Optional<String> read = RemoteJarToml.read(uri, HttpClient.newHttpClient());
            assertTrue(read.isPresent());
            assertTrue(read.get().contains("1.21.1-4.1.7"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readsNestedJarJarTomlOverRangeAndReturnsEmptyWhenNoTomlExists() throws Exception {
        byte[] nestedJar = buildPaddedJar(NESTED_TOML, null, 4096);
        byte[] jarWithNested = buildPaddedJar(SAMPLE_TOML, nestedJar, 200_000);
        byte[] jarNoToml = buildPaddedJar(null, null, 120_000);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/nested.jar", ex -> serveRange(ex, jarWithNested));
            server.createContext("/empty.jar", ex -> serveRange(ex, jarNoToml));
            server.start();

            HttpClient client = HttpClient.newHttpClient();
            int port = server.getAddress().getPort();

            Optional<RemoteJarToml.JarTomlBundle> bundle =
                    RemoteJarToml.readBundle(URI.create("http://127.0.0.1:" + port + "/nested.jar"), client);
            assertTrue(bundle.isPresent());
            assertEquals(1, bundle.get().nested().size());
            assertTrue(bundle.get().nested().get(0).toml().contains("modId=\"flywheel\""));

            Optional<String> missing =
                    RemoteJarToml.read(URI.create("http://127.0.0.1:" + port + "/empty.jar"), client);
            assertTrue(missing.isEmpty(), "jar with no toml must return empty");
        } finally {
            server.stop(0);
        }
    }

    private static void serveRange(com.sun.net.httpserver.HttpExchange ex, byte[] bytes) throws IOException {
        String range = ex.getRequestHeaders().getFirst("Range");
        if (range == null || !range.startsWith("bytes=")) {
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
            return;
        }
        long[] slice = resolveRange(range.substring(6), bytes.length);
        int start = (int) slice[0];
        int end = (int) slice[1];
        int len = end - start + 1;
        ex.getResponseHeaders().set("Accept-Ranges", "bytes");
        ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + bytes.length);
        ex.sendResponseHeaders(206, len);
        ex.getResponseBody().write(bytes, start, len);
        ex.close();
    }

    private static long[] resolveRange(String spec, int total) {
        if (spec.startsWith("-")) {
            long suffix = Long.parseLong(spec.substring(1).strip());
            long start = Math.max(0, total - suffix);
            return new long[]{start, total - 1};
        }
        int dash = spec.indexOf('-');
        long start = Long.parseLong(spec.substring(0, dash).strip());
        long end = Long.parseLong(spec.substring(dash + 1).strip());
        return new long[]{Math.max(0, start), Math.min(total - 1, end)};
    }

    private static byte[] buildPaddedJar(String toml, byte[] storedNestedJar, int assetPaddingBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            if (toml != null) {
                zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
                zos.write(toml.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            if (storedNestedJar != null) {
                ZipEntry nested = new ZipEntry("META-INF/jarjar/flywheel-1.0.1.jar");
                nested.setMethod(ZipEntry.STORED);
                nested.setSize(storedNestedJar.length);
                nested.setCompressedSize(storedNestedJar.length);
                CRC32 crc = new CRC32();
                crc.update(storedNestedJar);
                nested.setCrc(crc.getValue());
                zos.putNextEntry(nested);
                zos.write(storedNestedJar);
                zos.closeEntry();
            }
            if (assetPaddingBytes > 0) {
                zos.putNextEntry(new ZipEntry("assets/mod/large.bin"));
                byte[] pad = new byte[assetPaddingBytes];
                new java.util.Random(42).nextBytes(pad);
                zos.write(pad);
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }
}
