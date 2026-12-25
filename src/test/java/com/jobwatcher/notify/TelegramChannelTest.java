package com.jobwatcher.notify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobwatcher.config.AppConfig.TelegramSettings;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.jobwatcher.notify.NotificationFormatterTest.item;
import static org.junit.jupiter.api.Assertions.*;

class TelegramChannelTest {
    private static final String TOKEN = "123:fake_secret-test";
    private static final String PATH = "/proxy/bot" + TOKEN + "/sendMessage";
    private static final String CHAT = "private-fake-chat";

    @Test
    void postsBatchesForEachChatAndLogsOnlySummary() throws Exception {
        var requests = new ConcurrentLinkedQueue<JsonNode>();
        var json = new ObjectMapper();
        var server = localServer();
        server.createContext(PATH, exchange -> {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod()) || !PATH.equals(exchange.getRequestURI().getRawPath())) {
                    respond(exchange, 400, "{}");
                    return;
                }
                requests.add(json.readTree(exchange.getRequestBody()));
                respond(exchange, 200, "{\"ok\": true}");
            }
        });
        server.start();
        try {
            List<String> log = new ArrayList<>();
            channel(server, TOKEN, List.of(CHAT, "-1002"), 3).send(List.of(item("Разработчик"), item("Инженер")),
                    1, Map.of(), log::add);
            assertEquals(List.of(CHAT, CHAT, "-1002", "-1002"),
                    requests.stream().map(request -> request.path("chat_id").asText()).toList());
            assertTrue(requests.element().path("text").asText().contains("Разработчик"));
            assertTrue(requests.element().path("disable_web_page_preview").booleanValue());
            assertFalse(requests.element().has("parse_mode"));
            assertEquals(1, log.size());
            assertFalse(log.getFirst().contains(CHAT));
            assertFalse(log.getFirst().contains(TOKEN));
            assertFalse(log.getFirst().contains("Разработчик"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refusesRedirectAndInvalidTokenWithoutLeakingSecrets() throws Exception {
        var redirected = new AtomicInteger();
        var server = localServer();
        server.createContext(PATH, exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Location", "/redirect?token=" + TOKEN);
                respond(exchange, 307, TOKEN);
            }
        });
        server.createContext("/redirect", exchange -> {
            try (exchange) {
                redirected.incrementAndGet();
                respond(exchange, 200, "{\"ok\": true}");
            }
        });
        server.start();
        try {
            assertTrue(failure(channel(server, TOKEN, List.of(CHAT), 3)).getMessage().contains("307"));
            failure(channel(server, TOKEN + "/?secret#", List.of(CHAT), 3));
            assertEquals(0, redirected.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsNegativeInvalidAndOversizedResponses() throws Exception {
        var server = localServer();
        var responses = new ConcurrentLinkedQueue<>(List.of("{\"ok\": true}", "{\"ok\": false, \"description\": \"" + TOKEN + "\"}",
                "{\"ok\": true} trailing", "{\"ok\": true, \"extra\": \"" + "x".repeat(16384) + "\"}"));
        server.createContext(PATH, exchange -> {
            try (exchange) {
                respond(exchange, responses.size() == 4 ? 201 : 200, responses.remove());
            }
        });
        server.start();
        try {
            var channel = channel(server, TOKEN, List.of(CHAT), 3);
            assertTrue(failure(channel).getMessage().contains("201"));
            failure(channel);
            failure(channel);
            failure(channel);
            assertTrue(responses.isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotExposeTransportException() {
        var settings = new TelegramSettings(true, TOKEN, List.of(CHAT), "https://example.test", 1);
        var channel = new TelegramChannel(settings, (request, handler) ->
                CompletableFuture.failedFuture(new IOException(request.uri() + " chat=" + CHAT)));
        failure(channel);
    }

    @Test
    void timeoutIncludesResponseBody() throws Exception {
        var server = localServer();
        var bodyStarted = new CountDownLatch(1);
        var releaseBody = new CountDownLatch(1);
        server.createContext(PATH, exchange -> {
            try (exchange) {
                byte[] body = "{\"ok\": true}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body, 0, 1);
                exchange.getResponseBody().flush();
                bodyStarted.countDown();
                if (releaseBody.await(8, TimeUnit.SECONDS)) {
                    exchange.getResponseBody().write(body, 1, body.length - 1);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var start = System.nanoTime();
            failure(channel(server, TOKEN, List.of(CHAT), 1));
            assertEquals(0, bodyStarted.getCount());
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(7));
        } finally {
            releaseBody.countDown();
            server.stop(0);
        }
    }

    private static IOException failure(TelegramChannel channel) {
        var error = assertThrows(SafeDeliveryException.class, () -> channel.send(List.of(item("Работа")), 1, Map.of(),
                line -> fail("Не должно быть журнала успешной отправки")));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains(TOKEN));
        assertFalse(error.getMessage().contains(CHAT));
        return error;
    }

    private static HttpServer localServer() throws IOException {
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    private static TelegramChannel channel(HttpServer server, String token, List<String> chats, int timeout) {
        return new TelegramChannel(new TelegramSettings(true, token, chats,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/proxy", timeout));
    }

    private static void respond(HttpExchange exchange, int status, String text) throws IOException {
        byte[] response = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
    }
}
