package dev.mcstatus.watchtower;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundedHttpPoolTest {

    @Test
    void productionShapeIsFourToThirtyTwoWithNoQueue() {
        ThreadPoolExecutor pool = BoundedHttpPool.create();
        try {
            assertEquals(4, pool.getCorePoolSize());
            assertEquals(32, pool.getMaximumPoolSize());
            assertEquals(60, pool.getKeepAliveTime(TimeUnit.SECONDS));
            assertEquals(0, pool.getQueue().remainingCapacity());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void fullPoolAnswers503AndFreesUpAfterwards() throws Exception {
        ThreadPoolExecutor pool = BoundedHttpPool.create(1, 2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch busy = new CountDownLatch(2);
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/slow", ex -> {
            busy.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            DashboardAuthHttp.sendText(ex, 200, "done");
        }).getFilters().add(new AnswerAlwaysFilter());
        http.setExecutor(pool);
        http.start();
        try {
            // each request gets its own connection, so each one needs its own pool thread
            String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/slow";
            List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                HttpClient client = HttpClient.newHttpClient();
                held.add(client.sendAsync(HttpRequest.newBuilder(URI.create(url)).build(),
                        HttpResponse.BodyHandlers.ofString()));
            }
            assertTrue(busy.await(10, TimeUnit.SECONDS));
            HttpResponse<String> refused = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(503, refused.statusCode());
            assertEquals("Busy, try again.", refused.body());
            release.countDown();
            for (CompletableFuture<HttpResponse<String>> f : held) {
                assertEquals(200, f.get(10, TimeUnit.SECONDS).statusCode());
            }
            HttpResponse<String> after = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, after.statusCode());
        } finally {
            release.countDown();
            http.stop(0);
            pool.shutdownNow();
        }
    }
}
