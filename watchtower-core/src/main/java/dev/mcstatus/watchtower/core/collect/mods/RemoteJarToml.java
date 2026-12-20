package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads {@code META-INF/neoforge.mods.toml} (and one-level nested {@code META-INF/jarjar/*.jar} tomls)
 * from a remote mod jar using HTTP {@code Range} requests against the ZIP central directory, falling back to
 * downloading that jar in memory only when range requests cannot be used. Never writes to {@code mods/}.
 */
public final class RemoteJarToml {

    private static final String NEO_TOML = "META-INF/neoforge.mods.toml";
    private static final String FORGE_TOML = "META-INF/mods.toml";
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final String USER_AGENT = "djinnbanter/WatchTower (mod requirements lookup)";
    private static final int TAIL_BYTES = 65_536;
    private static final int MAX_EOCD_SCAN = 65_557;
    private static final int MAX_ENTRY_BYTES = 4 * 1024 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    public record NestedJarToml(String path, String toml, String manifestVersion) {
    }

    public record JarTomlBundle(String toml, String manifestVersion, List<NestedJarToml> nested) {
        public JarTomlBundle {
            nested = nested == null ? List.of() : List.copyOf(nested);
        }
    }

    record FetchResponse(int statusCode, String contentRange, byte[] body) {
    }

    @FunctionalInterface
    interface RangeFetcher {
        FetchResponse get(URI uri, String rangeHeader) throws IOException, InterruptedException;
    }

    /** Test seam for deterministic scan tests without real HTTP traffic. */
    static volatile RangeFetcher fetcherForTests;

    private record CdEntry(
            String name,
            int method,
            long compressedSize,
            long uncompressedSize,
            long localHeaderOffset) {
    }

    private RemoteJarToml() {
    }

    /** Read {@code META-INF/neoforge.mods.toml} (or fallback {@code META-INF/mods.toml}) using HTTP Range requests. */
    public static Optional<String> read(URI jarUrl, HttpClient client) {
        return readBundle(jarUrl, client)
                .map(JarTomlBundle::toml)
                .filter(s -> !s.isBlank());
    }

    /** Read {@code META-INF/neoforge.mods.toml} through {@link Outbound} under {@link OutboundCalls#MODRINTH_LOOKUP}. */
    public static Optional<String> read(URI jarUrl, Outbound outbound) {
        return readBundle(jarUrl, outbound)
                .map(JarTomlBundle::toml)
                .filter(s -> !s.isBlank());
    }

    /** Read primary TOML, manifest Implementation-Version, and one-level nested jar TOMLs. */
    public static Optional<JarTomlBundle> readBundle(URI jarUrl, HttpClient client) {
        if (jarUrl == null) {
            return Optional.empty();
        }
        RangeFetcher testFetcher = fetcherForTests;
        if (testFetcher != null) {
            return readBundle(jarUrl, testFetcher);
        }
        if (client == null) {
            return readBundle(jarUrl, Internet.outbound());
        }
        return readBundle(jarUrl, httpClientFetcher(client));
    }

    /** Read primary TOML, manifest Implementation-Version, and one-level nested jar TOMLs via {@link Outbound}. */
    public static Optional<JarTomlBundle> readBundle(URI jarUrl, Outbound outbound) {
        if (jarUrl == null) {
            return Optional.empty();
        }
        RangeFetcher testFetcher = fetcherForTests;
        if (testFetcher != null) {
            return readBundle(jarUrl, testFetcher);
        }
        if (outbound == null) {
            return Optional.empty();
        }
        return readBundle(jarUrl, outboundFetcher(outbound));
    }

    static Optional<JarTomlBundle> readBundle(URI jarUrl, RangeFetcher fetcher) {
        if (jarUrl == null || fetcher == null) {
            return Optional.empty();
        }
        try {
            FetchResponse tail = fetcher.get(jarUrl, "bytes=-" + TAIL_BYTES);
            if (tail.statusCode() == 200) {
                return parseFullZipBytes(tail.body());
            }
            if (tail.statusCode() != 206) {
                return fullDownloadFallback(jarUrl, fetcher);
            }
            long[] range = parseContentRange(tail.contentRange());
            if (range == null || tail.body() == null || tail.body().length < 22) {
                return fullDownloadFallback(jarUrl, fetcher);
            }
            if (range[0] == 0L && tail.body().length >= range[2]) {
                return parseFullZipBytes(tail.body());
            }
            Optional<JarTomlBundle> ranged = readZipWindow(
                    jarUrl, fetcher, 0L, range[2], range[0], tail.body(), true);
            return ranged != null ? ranged : fullDownloadFallback(jarUrl, fetcher);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static Optional<JarTomlBundle> fullDownloadFallback(URI jarUrl, RangeFetcher fetcher)
            throws IOException, InterruptedException {
        FetchResponse full = fetcher.get(jarUrl, null);
        if (full.statusCode() < 200 || full.statusCode() >= 300 || full.body() == null) {
            return Optional.empty();
        }
        return parseFullZipBytes(full.body());
    }

    /**
     * Reads a zip archive residing inside {@code [baseOffset, baseOffset + totalSize)} using Range requests.
     * Returns {@code null} when structure requires full-zip fallback, or {@code Optional} on definitive parse/absence.
     */
    private static Optional<JarTomlBundle> readZipWindow(
            URI jarUrl,
            RangeFetcher fetcher,
            long baseOffset,
            long totalSize,
            long tailRelStart,
            byte[] tailBytes,
            boolean readNested) throws IOException, InterruptedException {
        int eocdPos = findEocd(tailBytes);
        if (eocdPos < 0) {
            return null;
        }
        ByteBuffer eocd = ByteBuffer.wrap(tailBytes, eocdPos, tailBytes.length - eocdPos)
                .slice()
                .order(ByteOrder.LITTLE_ENDIAN);
        int diskEntries = eocd.getShort(10) & 0xFFFF;
        long cdSize = eocd.getInt(12) & 0xFFFFFFFFL;
        long cdOffset = eocd.getInt(16) & 0xFFFFFFFFL;
        if (diskEntries == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL || cdSize <= 0) {
            return null;
        }
        if (cdOffset + cdSize > totalSize || cdSize > 16L * 1024L * 1024L) {
            return null;
        }

        byte[] cdBytes;
        if (cdOffset >= tailRelStart && (cdOffset - tailRelStart) + cdSize <= tailBytes.length) {
            int start = (int) (cdOffset - tailRelStart);
            cdBytes = new byte[(int) cdSize];
            System.arraycopy(tailBytes, start, cdBytes, 0, (int) cdSize);
        } else {
            FetchResponse cdResp = fetchRange(fetcher, jarUrl, baseOffset + cdOffset, baseOffset + cdOffset + cdSize - 1);
            if (cdResp.statusCode() == 200 && baseOffset == 0L) {
                return parseFullZipBytes(cdResp.body());
            }
            if (cdResp.statusCode() != 206 || cdResp.body() == null || cdResp.body().length < cdSize) {
                return null;
            }
            cdBytes = cdResp.body();
        }

        List<CdEntry> entries = parseCentralDirectory(cdBytes);
        if (entries == null) {
            return null;
        }
        CdEntry neo = null;
        CdEntry forge = null;
        CdEntry manifest = null;
        List<CdEntry> nestedEntries = new ArrayList<>();
        for (CdEntry e : entries) {
            String norm = e.name().replace('\\', '/');
            if (NEO_TOML.equals(norm)) {
                neo = e;
            } else if (FORGE_TOML.equals(norm)) {
                forge = e;
            } else if (MANIFEST.equals(norm)) {
                manifest = e;
            } else if (readNested && ModJarMetadataReader.isOneLevelNestedJar(norm)) {
                nestedEntries.add(e);
            }
        }
        CdEntry primary = neo != null ? neo : forge;
        if (primary == null && nestedEntries.isEmpty()) {
            return Optional.empty();
        }

        String primaryToml = null;
        if (primary != null) {
            byte[] bytes = fetchEntryBytes(fetcher, jarUrl, baseOffset, totalSize, primary);
            if (bytes == null) {
                return null;
            }
            primaryToml = new String(bytes, StandardCharsets.UTF_8);
        }

        String manifestVersion = null;
        if (manifest != null && primaryToml != null && primaryToml.contains("${file.jarVersion}")) {
            byte[] mfBytes = fetchEntryBytes(fetcher, jarUrl, baseOffset, totalSize, manifest);
            if (mfBytes != null) {
                manifestVersion = parseManifestVersion(mfBytes);
            }
        }

        List<NestedJarToml> nested = new ArrayList<>();
        for (CdEntry ne : nestedEntries) {
            Optional<JarTomlBundle> sub = readNestedEntry(fetcher, jarUrl, baseOffset, totalSize, ne);
            if (sub == null) {
                return null; // structure couldn't be read cleanly via ranges -> trigger full fallback once
            }
            sub.ifPresent(bundle -> nested.add(new NestedJarToml(ne.name().replace('\\', '/'),
                    bundle.toml(), bundle.manifestVersion())));
        }

        if (primaryToml == null && nested.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new JarTomlBundle(primaryToml, manifestVersion, nested));
    }

    private static Optional<JarTomlBundle> readNestedEntry(
            RangeFetcher fetcher,
            URI jarUrl,
            long parentBase,
            long parentTotalSize,
            CdEntry nestedEntry) throws IOException, InterruptedException {
        if (nestedEntry.method() == 0 && nestedEntry.compressedSize() > 22) {
            long lfhStart = parentBase + nestedEntry.localHeaderOffset();
            long lfhEnd = Math.min(parentBase + parentTotalSize - 1,
                    lfhStart + 30 + nestedEntry.name().getBytes(StandardCharsets.UTF_8).length + 256);
            FetchResponse lfhResp = fetchRange(fetcher, jarUrl, lfhStart, lfhEnd);
            if (lfhResp.statusCode() != 206 || lfhResp.body() == null) {
                return null;
            }
            int dataOffset = localDataOffset(lfhResp.body());
            if (dataOffset < 0) {
                return null;
            }
            long nestedBase = lfhStart + dataOffset;
            long nestedSize = nestedEntry.compressedSize();
            long tailLen = Math.min(TAIL_BYTES, nestedSize);
            long tailRelStart = nestedSize - tailLen;
            FetchResponse subTail = fetchRange(fetcher, jarUrl, nestedBase + tailRelStart, nestedBase + nestedSize - 1);
            if (subTail.statusCode() != 206 || subTail.body() == null) {
                return null;
            }
            Optional<JarTomlBundle> inner = readZipWindow(
                    jarUrl, fetcher, nestedBase, nestedSize, tailRelStart, subTail.body(), false);
            if (inner != null) {
                return inner;
            }
        }
        if (nestedEntry.compressedSize() <= MAX_ENTRY_BYTES) {
            byte[] nestedZipBytes = fetchEntryBytes(fetcher, jarUrl, parentBase, parentTotalSize, nestedEntry);
            if (nestedZipBytes != null) {
                return parseFullZipBytes(nestedZipBytes, false);
            }
        }
        return null;
    }

    private static byte[] fetchEntryBytes(
            RangeFetcher fetcher,
            URI jarUrl,
            long baseOffset,
            long totalSize,
            CdEntry entry) throws IOException, InterruptedException {
        if (entry.compressedSize() < 0 || entry.compressedSize() > MAX_ENTRY_BYTES
                || entry.uncompressedSize() > MAX_ENTRY_BYTES) {
            return null;
        }
        long start = baseOffset + entry.localHeaderOffset();
        int nameBytesEstimate = Math.max(entry.name().length() * 3, 64);
        long end = Math.min(baseOffset + totalSize - 1, start + 30 + nameBytesEstimate + 256 + entry.compressedSize());
        if (end < start) {
            return null;
        }
        FetchResponse resp = fetchRange(fetcher, jarUrl, start, end);
        if (resp.statusCode() != 206 || resp.body() == null) {
            return null;
        }
        byte[] window = resp.body();
        int dataOffset = localDataOffset(window);
        if (dataOffset < 0) {
            return null;
        }
        if (dataOffset + entry.compressedSize() > window.length) {
            long exactStart = start + dataOffset;
            long exactEnd = exactStart + entry.compressedSize() - 1;
            if (exactEnd >= baseOffset + totalSize) {
                return null;
            }
            FetchResponse dataResp = fetchRange(fetcher, jarUrl, exactStart, exactEnd);
            if (dataResp.statusCode() != 206 || dataResp.body() == null
                    || dataResp.body().length < entry.compressedSize()) {
                return null;
            }
            return decompress(dataResp.body(), 0, (int) entry.compressedSize(), entry.method());
        }
        return decompress(window, dataOffset, (int) entry.compressedSize(), entry.method());
    }

    private static byte[] decompress(byte[] buf, int offset, int len, int method) throws IOException {
        if (method == 0) {
            byte[] out = new byte[len];
            System.arraycopy(buf, offset, out, 0, len);
            return out;
        }
        if (method != 8) {
            return null;
        }
        Inflater inflater = new Inflater(true);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            inflater.setInput(buf, offset, len);
            byte[] chunk = new byte[4096];
            while (!inflater.finished()) {
                int n = inflater.inflate(chunk);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        break;
                    }
                } else {
                    if (out.size() + n > MAX_ENTRY_BYTES) {
                        return null;
                    }
                    out.write(chunk, 0, n);
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException("Bad DEFLATE stream in remote jar", e);
        } finally {
            inflater.end();
        }
    }

    private static Optional<JarTomlBundle> parseFullZipBytes(byte[] zipBytes) {
        return parseFullZipBytes(zipBytes, true);
    }

    private static Optional<JarTomlBundle> parseFullZipBytes(byte[] zipBytes, boolean readNested) {
        if (zipBytes == null || zipBytes.length < 22) {
            return Optional.empty();
        }
        String neoToml = null;
        String forgeToml = null;
        String manifestVersion = null;
        Map<String, JarTomlBundle> nestedMap = new LinkedHashMap<>();

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                if (ze.isDirectory() || ze.getName() == null) {
                    continue;
                }
                String name = ze.getName().replace('\\', '/');
                if (NEO_TOML.equals(name)) {
                    neoToml = new String(readBounded(zis, MAX_ENTRY_BYTES), StandardCharsets.UTF_8);
                } else if (FORGE_TOML.equals(name) && neoToml == null) {
                    forgeToml = new String(readBounded(zis, MAX_ENTRY_BYTES), StandardCharsets.UTF_8);
                } else if (MANIFEST.equals(name)) {
                    manifestVersion = parseManifestVersion(readBounded(zis, MAX_ENTRY_BYTES));
                } else if (readNested && ModJarMetadataReader.isOneLevelNestedJar(name)) {
                    byte[] nestedBytes = readBounded(zis, 16 * 1024 * 1024);
                    parseFullZipBytes(nestedBytes, false).ifPresent(b -> nestedMap.put(name, b));
                }
            }
        } catch (IOException ignored) {
            return Optional.empty();
        }

        String toml = neoToml != null ? neoToml : forgeToml;
        List<NestedJarToml> nested = new ArrayList<>();
        for (var e : nestedMap.entrySet()) {
            nested.add(new NestedJarToml(e.getKey(), e.getValue().toml(), e.getValue().manifestVersion()));
        }
        if ((toml == null || toml.isBlank()) && nested.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new JarTomlBundle(toml, manifestVersion, nested));
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (out.size() + n > maxBytes) {
                break;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String parseManifestVersion(byte[] mfBytes) {
        if (mfBytes == null || mfBytes.length == 0) {
            return null;
        }
        try (InputStream in = new ByteArrayInputStream(mfBytes)) {
            var mf = new java.util.jar.Manifest(in);
            String ver = mf.getMainAttributes().getValue("Implementation-Version");
            return ver != null && !ver.isBlank() ? ver.strip() : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static int findEocd(byte[] buf) {
        int min = Math.max(0, buf.length - MAX_EOCD_SCAN);
        for (int i = buf.length - 22; i >= min; i--) {
            if (buf[i] == 0x50 && buf[i + 1] == 0x4B && buf[i + 2] == 0x05 && buf[i + 3] == 0x06) {
                int commentLen = (buf[i + 20] & 0xFF) | ((buf[i + 21] & 0xFF) << 8);
                if (i + 22 + commentLen == buf.length) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<CdEntry> parseCentralDirectory(byte[] cd) {
        List<CdEntry> out = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos + 46 <= cd.length) {
            int sig = bb.getInt(pos);
            if (sig != 0x02014B50) {
                return null;
            }
            int method = bb.getShort(pos + 10) & 0xFFFF;
            long compSize = bb.getInt(pos + 20) & 0xFFFFFFFFL;
            long uncompSize = bb.getInt(pos + 24) & 0xFFFFFFFFL;
            int nameLen = bb.getShort(pos + 28) & 0xFFFF;
            int extraLen = bb.getShort(pos + 30) & 0xFFFF;
            int commentLen = bb.getShort(pos + 32) & 0xFFFF;
            long localOffset = bb.getInt(pos + 42) & 0xFFFFFFFFL;
            int next = pos + 46 + nameLen + extraLen + commentLen;
            if (next > cd.length) {
                return null;
            }
            if (compSize == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL) {
                return null; // ZIP64 entry -> fall back to full GET
            }
            String name = new String(cd, pos + 46, nameLen, StandardCharsets.UTF_8);
            out.add(new CdEntry(name, method, compSize, uncompSize, localOffset));
            pos = next;
        }
        return out;
    }

    private static int localDataOffset(byte[] lfhWindow) {
        if (lfhWindow == null || lfhWindow.length < 30) {
            return -1;
        }
        ByteBuffer bb = ByteBuffer.wrap(lfhWindow).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != 0x04034B50) {
            return -1;
        }
        int nameLen = bb.getShort(26) & 0xFFFF;
        int extraLen = bb.getShort(28) & 0xFFFF;
        return 30 + nameLen + extraLen;
    }

    private static long[] parseContentRange(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String s = header.strip().toLowerCase(Locale.ROOT);
        if (!s.startsWith("bytes ")) {
            return null;
        }
        int slash = s.indexOf('/');
        int dash = s.indexOf('-', 6);
        if (slash <= dash || dash < 7) {
            return null;
        }
        try {
            long start = Long.parseLong(s.substring(6, dash).strip());
            long end = Long.parseLong(s.substring(dash + 1, slash).strip());
            String totalStr = s.substring(slash + 1).strip();
            if ("*".equals(totalStr)) {
                return null;
            }
            long total = Long.parseLong(totalStr);
            if (start < 0 || end < start || total <= end) {
                return null;
            }
            return new long[]{start, end, total};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static FetchResponse fetchRange(RangeFetcher fetcher, URI uri, long startInclusive, long endInclusive)
            throws IOException, InterruptedException {
        return fetcher.get(uri, "bytes=" + startInclusive + "-" + endInclusive);
    }

    private static RangeFetcher httpClientFetcher(HttpClient client) {
        return (uri, rangeHeader) -> {
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", USER_AGENT)
                    .GET();
            if (rangeHeader != null && !rangeHeader.isBlank()) {
                req.header("Range", rangeHeader);
            }
            HttpResponse<byte[]> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new FetchResponse(
                    resp.statusCode(),
                    resp.headers().firstValue("Content-Range").orElse(null),
                    resp.body());
        };
    }

    private static RangeFetcher outboundFetcher(Outbound outbound) {
        return (uri, rangeHeader) -> {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", USER_AGENT);
            if (rangeHeader != null && !rangeHeader.isBlank()) {
                headers.put("Range", rangeHeader);
            }
            HttpResponse<byte[]> resp = outbound.get(OutboundCalls.MODRINTH_LOOKUP.name(), uri, headers);
            return new FetchResponse(
                    resp.statusCode(),
                    resp.headers().firstValue("Content-Range").orElse(null),
                    resp.body());
        };
    }
}
