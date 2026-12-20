package dev.mcstatus.watchtower.core.backup.source;

import dev.mcstatus.watchtower.core.net.Outbound;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.net.OutboundRefused;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Lists a bucket on any service that speaks the S3 list call (Amazon S3, Backblaze B2, MinIO, Cloudflare R2,
 * Wasabi) with a signed GET and nothing else. Path style addresses, so one code path serves them all.
 */
public final class S3SourceCheck implements BackupSourceCheck {

    /** The most list pages one check reads. A bucket with more than this many objects is counted up to here. */
    static final int MAX_PAGES = 5;

    /** The most keys one list page asks for, so a page stays well under the response cap. */
    static final int MAX_KEYS = 500;

    /** One deadline for the whole check, so Check now never holds a request for minutes. */
    static final Duration CHECK_DEADLINE = Duration.ofSeconds(30);

    public static final String ERR_NOT_SET_UP = "not_set_up";
    public static final String ERR_REFUSED_KEYS = "refused_keys";
    public static final String ERR_NOT_FOUND = "not_found";
    public static final String ERR_SERVICE = "service_error";
    public static final String ERR_UNREACHABLE = "unreachable";
    public static final String ERR_TIMED_OUT = "timed_out";
    public static final String ERR_TOO_LARGE = "too_large";
    public static final String ERR_BAD_ANSWER = "bad_answer";
    public static final String ERR_OFF = "off";
    public static final String ERR_TOO_MANY = "too_many";

    private static final DateTimeFormatter AMZ_DATE =
            dev.mcstatus.watchtower.core.util.Times.pattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter OUT_TIME =
            dev.mcstatus.watchtower.core.util.Times.pattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final Outbound outbound;
    private final String scheme;
    private final java.util.function.LongSupplier nanos;

    /** @param scheme {@code https} in production; tests pass {@code http} for a loopback server. */
    public S3SourceCheck(Outbound outbound, String scheme) {
        this(outbound, scheme, System::nanoTime);
    }

    /** Tests pass a clock they can move, to prove the deadline without waiting for it. */
    S3SourceCheck(Outbound outbound, String scheme, java.util.function.LongSupplier nanos) {
        this.outbound = outbound;
        this.scheme = scheme;
        this.nanos = nanos;
    }

    @Override
    public SourceResult check(SourceConfig c, int freshHours, Instant now) {
        String checkedAt = OUT_TIME.format(now);
        if (!c.complete()) {
            return error(c, checkedAt, ERR_NOT_SET_UP);
        }
        int count = 0;
        Instant newest = null;
        long newestSize = 0;
        String token = null;
        long started = nanos.getAsLong();
        try {
            for (int page = 0; page < MAX_PAGES; page++) {
                if (page > 0 && nanos.getAsLong() - started >= CHECK_DEADLINE.toNanos()) {
                    break;
                }
                Map<String, String> q = new LinkedHashMap<>();
                q.put("list-type", "2");
                q.put("max-keys", String.valueOf(MAX_KEYS));
                if (c.prefix() != null && !c.prefix().isBlank()) {
                    q.put("prefix", c.prefix().strip());
                }
                if (token != null) {
                    q.put("continuation-token", token);
                }
                HttpResponse<byte[]> r = list(c, q, now);
                int code = r.statusCode();
                if (code == 401 || code == 403) {
                    return error(c, checkedAt, ERR_REFUSED_KEYS);
                }
                if (code == 404) {
                    return error(c, checkedAt, ERR_NOT_FOUND);
                }
                if (code < 200 || code >= 300) {
                    return error(c, checkedAt, ERR_SERVICE);
                }
                Document doc = parse(r.body());
                token = null;
                NodeList contents = doc.getElementsByTagNameNS("*", "Contents");
                for (int i = 0; i < contents.getLength(); i++) {
                    Element e = (Element) contents.item(i);
                    String key = text(e, "Key");
                    if (key == null || key.endsWith("/")) {
                        continue;
                    }
                    count++;
                    Instant when = Instant.parse(text(e, "LastModified"));
                    if (newest == null || when.isAfter(newest)) {
                        newest = when;
                        String size = text(e, "Size");
                        newestSize = size == null ? 0 : Long.parseLong(size.strip());
                    }
                }
                if ("true".equalsIgnoreCase(text(doc.getDocumentElement(), "IsTruncated"))) {
                    token = text(doc.getDocumentElement(), "NextContinuationToken");
                }
                if (token == null) {
                    break;
                }
            }
        } catch (OutboundRefused e) {
            return error(c, checkedAt, ERR_OFF);
        } catch (HttpTimeoutException e) {
            return error(c, checkedAt, ERR_TIMED_OUT);
        } catch (IOException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            return error(c, checkedAt, m.contains("larger") || m.contains("too large") || m.contains("cap")
                    ? ERR_TOO_LARGE : ERR_UNREACHABLE);
        } catch (RuntimeException | javax.xml.parsers.ParserConfigurationException
                | org.xml.sax.SAXException e) {
            return error(c, checkedAt, ERR_BAD_ANSWER);
        }
        boolean truncated = token != null;
        boolean fresh = newest != null && !newest.isBefore(now.minus(Duration.ofHours(freshHours)));
        if (truncated && !fresh) {
            // The list stopped early and no fresh object was seen: a newer one may sit in the part not read.
            return new SourceResult(c.id(), c.label(), SourceResult.ERROR, 0, null, null, checkedAt, ERR_TOO_MANY,
                    true);
        }
        if (count == 0) {
            return new SourceResult(c.id(), c.label(), SourceResult.EMPTY, 0, null, null, checkedAt, null);
        }
        return new SourceResult(c.id(), c.label(), fresh ? SourceResult.OK : SourceResult.STALE, count,
                OUT_TIME.format(newest), newestSize, checkedAt, null, truncated);
    }

    private HttpResponse<byte[]> list(SourceConfig c, Map<String, String> query, Instant now) throws IOException {
        StringBuilder qs = new StringBuilder();
        for (Map.Entry<String, String> e : query.entrySet()) {
            if (qs.length() > 0) {
                qs.append('&');
            }
            qs.append(SigV4Signer.encode(e.getKey())).append('=').append(SigV4Signer.encode(e.getValue()));
        }
        String authority = c.endpoint().strip();
        URI uri = URI.create(scheme + "://" + authority + "/" + SigV4Signer.encode(c.bucket().strip()) + "?" + qs);
        String empty = SigV4Signer.sha256Hex("");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", authority);
        headers.put("x-amz-content-sha256", empty);
        headers.put("x-amz-date", AMZ_DATE.format(now));
        String region = c.region() == null || c.region().isBlank() ? "us-east-1" : c.region().strip();
        SigV4Signer.Result signed = SigV4Signer.sign("GET", uri, headers, empty, c.accessKey().strip(),
                c.secretKey().strip(), region, "s3", now, true);
        Map<String, String> send = new LinkedHashMap<>();
        send.put("x-amz-content-sha256", empty);
        send.put("x-amz-date", headers.get("x-amz-date"));
        send.put("Authorization", signed.authorization());
        return outbound.get(OutboundCalls.BACKUP_S3_LIST.name(), uri, send);
    }

    private static Document parse(byte[] body) throws javax.xml.parsers.ParserConfigurationException,
            org.xml.sax.SAXException, IOException {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(body));
    }

    private static String text(Element parent, String tag) {
        NodeList n = parent.getElementsByTagNameNS("*", tag);
        return n.getLength() == 0 ? null : n.item(0).getTextContent();
    }

    private static SourceResult error(SourceConfig c, String checkedAt, String code) {
        return new SourceResult(c.id(), c.label(), SourceResult.ERROR, 0, null, null, checkedAt, code);
    }
}
