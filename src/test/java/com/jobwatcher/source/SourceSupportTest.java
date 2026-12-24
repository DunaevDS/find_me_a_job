package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceSupportTest {
    private static final URI URI_UNDER_TEST = URI.create("https://example.test/search?q=java");

    @Test
    void instantDateParsesDateAsStartOfMoscowDay() {
        assertEquals(Instant.parse("2026-12-17T21:00:00Z"), SourceSupport.instantDate("2026-12-18"));
        assertEquals(Instant.parse("2026-01-14T21:00:00Z"), SourceSupport.instantDate(" 2026-01-15 "));
        assertEquals(Instant.parse("2026-06-30T21:00:00Z"), SourceSupport.instantDate("2026-07-01"));
    }

    @Test
    void instantDateReturnsNullForNullOrInvalidValues() {
        List<String> invalid = List.of(
                "", "   ", "2026-12-18T10:00:00+03:00", "2026-12-18T00:00:00Z",
                "18.12.2026", "2026/12/18", "2026-13-01", "2026-02-30", "not-a-date");
        for (String value : invalid) {
            assertNull(SourceSupport.instantDate(value), value);
        }
        assertNull(SourceSupport.instantDate(null));
    }

    @Test
    void instantStillParsesOffsetDateTime() {
        assertEquals(Instant.parse("2026-12-17T13:27:11Z"),
                SourceSupport.instant("2026-12-17T16:27:11+03:00"));
        assertNull(SourceSupport.instant("2026-12-18"));
    }

    @Test
    void getPassesCustomTimeoutToOverridableTransportMethod() throws Exception {
        CapturingTransport transport = new CapturingTransport();

        SourceSupport.Response response = SourceSupport.get(transport, URI_UNDER_TEST, "UA/1.0", "text/html", 90);

        assertEquals("modern", response.body());
        assertEquals(List.of(Duration.ofSeconds(90)), transport.timeouts);
        assertEquals(0, transport.legacyCalls.get());
    }

    @Test
    void getUsesDefaultTwentySecondTimeoutWhenTimeoutSecondsAbsentOrNull() throws Exception {
        CapturingTransport transport = new CapturingTransport();

        assertEquals("modern", SourceSupport.get(transport, URI_UNDER_TEST, "UA/1.0", "text/html").body());
        assertEquals("modern", SourceSupport.get(transport, URI_UNDER_TEST, "UA/1.0", "text/html", null).body());

        assertEquals(List.of(Duration.ofSeconds(20), Duration.ofSeconds(20)), transport.timeouts);
        assertEquals(0, transport.legacyCalls.get());
    }

    @Test
    void getChecksStatusAfterTimeoutAwareCall() {
        CapturingTransport transport = new CapturingTransport();
        transport.statusCode = 429;

        SourceSupport.HttpStatusException error = assertThrows(SourceSupport.HttpStatusException.class,
                () -> SourceSupport.get(transport, URI_UNDER_TEST, "UA/1.0", "application/json", 75));

        assertEquals(429, error.statusCode());
        assertEquals(List.of(Duration.ofSeconds(75)), transport.timeouts);
    }

    @Test
    void legacyTransportImplementingOnlyThreeArgMethodRemainsCompatible() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        SourceSupport.Transport legacy = (uri, userAgent, accept) -> {
            calls.incrementAndGet();
            return new SourceSupport.Response(200, "legacy");
        };

        assertEquals("legacy", SourceSupport.get(legacy, URI_UNDER_TEST, "UA/1.0", "text/html", 45).body());
        assertEquals("legacy", SourceSupport.get(legacy, URI_UNDER_TEST, "UA/1.0", "text/html").body());
        assertEquals(2, calls.get());
        assertEquals(HttpSettings.defaults(), legacy.settings());
    }

    @Test
    void getUsesTransportSettingsUnlessSiteOverridesTimeout() throws Exception {
        HttpSettings settings = new HttpSettings(7, "Browser/2", 0, 0, 16, 600);
        CapturingTransport transport = new CapturingTransport() {
            @Override
            public HttpSettings settings() {
                return settings;
            }
        };

        SourceSupport.get(transport, URI_UNDER_TEST, "UA", "text/html");
        SourceSupport.get(transport, URI_UNDER_TEST, "UA", "text/html", 3);

        assertEquals(List.of(Duration.ofSeconds(7), Duration.ofSeconds(3)), transport.timeouts);
    }

    @Test
    void httpTransportExposesSettingsAndRetriesTransientStatus() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = startServer(exchange -> {
            try (exchange) {
                if (calls.incrementAndGet() == 1) {
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    byte[] userAgent = exchange.getRequestHeaders().getFirst("User-Agent").getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, userAgent.length);
                    exchange.getResponseBody().write(userAgent);
                }
            }
        });
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpSettings settings = new HttpSettings(5, "Browser/2", 1, 0, 20, 600);
            SourceSupport.Transport transport = SourceSupport.httpTransport(client, settings);

            assertEquals(settings, transport.settings());
            assertEquals("Browser/2", SourceSupport.get(transport, serverUri(server),
                    transport.settings().browserUserAgent(), "text/html").body());
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpTransportDoesNotRetryForbiddenStatus() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = startServer(exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.sendResponseHeaders(403, -1);
            }
        });
        try (HttpClient client = HttpClient.newHttpClient()) {
            SourceSupport.Transport transport = SourceSupport.httpTransport(client,
                    new HttpSettings(5, "UA", 2, 0, 20, 600));

            SourceSupport.HttpStatusException error = assertThrows(SourceSupport.HttpStatusException.class,
                    () -> SourceSupport.get(transport, serverUri(server), "UA", "text/html"));

            assertEquals(403, error.statusCode());
            assertEquals(1, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpTransportAppliesByteLimitToChunkedUtf8AndDoesNotRetryOversize() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = startServer(exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write("\u0416".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
                exchange.getResponseBody().write("\u0416".getBytes(StandardCharsets.UTF_8));
            }
        });
        try (HttpClient client = HttpClient.newHttpClient()) {
            SourceSupport.Transport atLimit = SourceSupport.httpTransport(client,
                    new HttpSettings(5, "UA", 2, 0, 4, 600));
            SourceSupport.Transport tooSmall = SourceSupport.httpTransport(client,
                    new HttpSettings(5, "UA", 2, 0, 3, 600));

            assertEquals("\u0416\u0416", atLimit.get(serverUri(server), "UA", "text/html").body());
            IOException error = assertThrows(IOException.class,
                    () -> tooSmall.get(serverUri(server), "UA", "text/html"));

            assertTrue(error.getMessage().contains("maxResponseBytes"));
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpTransportTimesOutWhileWaitingForRestOfBody() throws Exception {
        CountDownLatch sentFirstByte = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = startServer(exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('a');
                exchange.getResponseBody().flush();
                sentFirstByte.countDown();
                try {
                    release.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        try (HttpClient client = HttpClient.newHttpClient()) {
            SourceSupport.Transport transport = SourceSupport.httpTransport(client,
                    new HttpSettings(2, "UA", 0, 0, 20, 600));
            try {
                assertThrows(HttpTimeoutException.class, () -> transport.get(serverUri(server), "UA", "text/html"));
                assertEquals(0, sentFirstByte.getCount());
            } finally {
                release.countDown();
            }
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer startServer(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static URI serverUri(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    private static class CapturingTransport implements SourceSupport.Transport {
        private final List<Duration> timeouts = new ArrayList<>();
        private final AtomicInteger legacyCalls = new AtomicInteger();
        private int statusCode = 200;

        @Override
        public SourceSupport.Response get(URI uri, String userAgent, String accept) throws IOException {
            legacyCalls.incrementAndGet();
            return new SourceSupport.Response(statusCode, "legacy");
        }

        @Override
        public SourceSupport.Response get(URI uri, String userAgent, String accept, Duration timeout) {
            timeouts.add(timeout);
            return new SourceSupport.Response(statusCode, "modern");
        }
    }
}
