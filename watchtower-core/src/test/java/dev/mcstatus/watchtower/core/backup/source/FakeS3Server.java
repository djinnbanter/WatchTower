package dev.mcstatus.watchtower.core.backup.source;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A stand-in for an S3 style service on a loopback ephemeral port (never 8787). It answers list calls only, with
 * whatever {@link #respond} is set to, and records every request it saw.
 */
final class FakeS3Server implements AutoCloseable {

    record Seen(String method, String path, String query, String authorization, String amzDate, String contentSha) {
    }

    private final HttpServer server;
    final List<Seen> requests = new CopyOnWriteArrayList<>();
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger maxInFlight = new AtomicInteger();
    volatile int status = 200;
    volatile String body = "";
    volatile long delayMillis;
    volatile byte[] rawBody;
    /** When set, page N (the continuation token tokN, or the first call for 0) answers pages.get(N). */
    volatile List<String> pages;

    FakeS3Server() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", ex -> {
            int now = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(now, Math::max);
            try {
                requests.add(new Seen(ex.getRequestMethod(), ex.getRequestURI().getRawPath(),
                        ex.getRequestURI().getRawQuery(), ex.getRequestHeaders().getFirst("Authorization"),
                        ex.getRequestHeaders().getFirst("x-amz-date"),
                        ex.getRequestHeaders().getFirst("x-amz-content-sha256")));
                if (delayMillis > 0) {
                    try {
                        Thread.sleep(delayMillis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                String answer = body;
                List<String> pg = pages;
                if (pg != null) {
                    String q = ex.getRequestURI().getRawQuery();
                    int at = q == null ? -1 : q.indexOf("continuation-token=tok");
                    int n = 0;
                    if (at >= 0) {
                        String rest = q.substring(at + "continuation-token=tok".length());
                        int amp = rest.indexOf('&');
                        n = Integer.parseInt(amp < 0 ? rest : rest.substring(0, amp));
                    }
                    answer = pg.get(Math.min(n, pg.size() - 1));
                }
                byte[] out = rawBody != null ? rawBody : answer.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/xml");
                ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
                if (out.length > 0) {
                    ex.getResponseBody().write(out);
                }
                ex.close();
            } catch (IOException ignored) {
                // the client gave up (a timeout or a size cap test)
            } finally {
                inFlight.decrementAndGet();
            }
        });
        server.start();
    }

    /** {@code 127.0.0.1:port}, as the owner would type an address. */
    String endpoint() {
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    /** A ListObjectsV2 answer with these objects: {key, iso time, size}. */
    static String listing(boolean truncated, String[]... objects) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<ListBucketResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><Name>bucket</Name>"
                + "<KeyCount>" + objects.length + "</KeyCount><MaxKeys>1000</MaxKeys><IsTruncated>" + truncated
                + "</IsTruncated>");
        if (truncated) {
            sb.append("<NextContinuationToken>tok1</NextContinuationToken>");
        }
        for (String[] o : objects) {
            sb.append("<Contents><Key>").append(o[0]).append("</Key><LastModified>").append(o[1])
                    .append("</LastModified><Size>").append(o[2]).append("</Size></Contents>");
        }
        return sb.append("</ListBucketResult>").toString();
    }

    /** Like {@link #listing} but the next token is tok<next>, or none when next is below 1. */
    static String page(int next, String[]... objects) {
        String xml = listing(next > 0, objects);
        return next > 0 ? xml.replace("tok1", "tok" + next) : xml;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
