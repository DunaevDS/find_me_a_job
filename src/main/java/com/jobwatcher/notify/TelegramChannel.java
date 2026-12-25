package com.jobwatcher.notify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobwatcher.config.AppConfig.TelegramSettings;
import com.jobwatcher.model.StoredVacancy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

public final class TelegramChannel implements NotificationChannel {
    private static final int MESSAGE_LIMIT = 4096;
    private static final int RESPONSE_LIMIT = 16 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    private final TelegramSettings settings;
    private final RequestTransport transport;

    public TelegramChannel(TelegramSettings settings) {
        this(settings, CLIENT::sendAsync);
    }

    TelegramChannel(TelegramSettings settings, RequestTransport transport) {
        this.settings = settings;
        this.transport = transport;
    }

    @Override
    public String id() {
        return "telegram";
    }

    @Override
    public void send(List<StoredVacancy> items, int batchSize, Map<String, String> labels, Consumer<String> log)
            throws IOException, InterruptedException {
        if (!settings.enabled() || items.isEmpty()) {
            return;
        }
        if (!settings.available()) {
            throw new SafeDeliveryException("Некорректные настройки Telegram");
        }
        var batches = NotificationFormatter.batches(items, batchSize, labels, MESSAGE_LIMIT);
        URI endpoint = endpoint();
        for (String chatId : settings.chatIds()) {
            for (var batch : batches) {
                sendBatch(endpoint, chatId, batch.text());
            }
        }
        log.accept("Telegram: отправлено вакансий — %d, пакетов — %d, чатов — %d"
                .formatted(items.size(), batches.size(), settings.chatIds().size()));
    }

    private URI endpoint() throws IOException {
        try {
            // available() проверяет схему, отсутствие query/fragment/userinfo и допустимые символы токена.
            URI base = URI.create(settings.apiBase());
            String path = base.getRawPath();
            String prefix = path.endsWith("/") ? path : path + "/";
            return URI.create(base.getScheme() + "://" + base.getRawAuthority() + prefix
                    + "bot" + settings.botToken() + "/sendMessage");
        } catch (IllegalArgumentException ex) {
            throw new SafeDeliveryException("Некорректный адрес Telegram API");
        }
    }

    private void sendBatch(URI endpoint, String chatId, String text) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Отправка Telegram прервана");
        }
        HttpResponse<byte[]> response;
        try {
            var payload = JSON.createObjectNode().put("chat_id", chatId).put("text", text)
                    .put("disable_web_page_preview", true);
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(settings.timeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(payload)))
                    .build();
            var pending = transport.send(request, ignored -> boundedBody());
            try {
                // Таймаут HttpRequest в Java 21 не гарантирует завершение чтения тела.
                response = pending.get(settings.timeoutSeconds(), TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                pending.cancel(true);
                throw new InterruptedException("Отправка Telegram прервана");
            } catch (TimeoutException ex) {
                pending.cancel(true);
                throw new SafeDeliveryException("Таймаут отправки Telegram");
            }
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof HttpTimeoutException) {
                throw new SafeDeliveryException("Таймаут отправки Telegram");
            }
            if (ex.getCause() instanceof ResponseTooLargeException) {
                throw new SafeDeliveryException("Ответ Telegram API слишком большой");
            }
            throw new SafeDeliveryException("Не удалось получить ответ Telegram API");
        } catch (RuntimeException ex) {
            throw new SafeDeliveryException("Не удалось получить ответ Telegram API");
        } catch (JsonProcessingException ex) {
            throw new SafeDeliveryException("Не удалось подготовить сообщение Telegram");
        }
        int status = response.statusCode();
        if (status != 200) {
            throw new SafeDeliveryException("Telegram API вернул HTTP " + status);
        }
        if (response.body().length > RESPONSE_LIMIT) {
            throw new SafeDeliveryException("Ответ Telegram API слишком большой");
        }
        try {
            var result = JSON.readTree(response.body());
            if (result != null && result.path("ok").isBoolean() && result.path("ok").booleanValue()) {
                return;
            }
        } catch (IOException | RuntimeException ex) {
            throw new SafeDeliveryException("Некорректный ответ Telegram API");
        }
        throw new SafeDeliveryException("Telegram API не подтвердил отправку сообщения");
    }

    private static HttpResponse.BodySubscriber<byte[]> boundedBody() {
        return new HttpResponse.BodySubscriber<>() {
            private final HttpResponse.BodySubscriber<byte[]> body = HttpResponse.BodySubscribers.ofByteArray();
            private Flow.Subscription subscription;
            private int remaining = RESPONSE_LIMIT;
            private boolean done;

            @Override
            public CompletionStage<byte[]> getBody() {
                return body.getBody();
            }

            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                this.subscription = subscription;
                body.onSubscribe(subscription);
            }

            @Override
            public void onNext(List<ByteBuffer> buffers) {
                if (done) return;
                for (ByteBuffer buffer : buffers) {
                    if (buffer.remaining() > remaining) {
                        onError(new ResponseTooLargeException());
                        subscription.cancel();
                        return;
                    }
                    remaining -= buffer.remaining();
                }
                body.onNext(buffers);
            }

            @Override
            public void onError(Throwable error) {
                if (done) return;
                done = true;
                body.onError(error);
            }

            @Override
            public void onComplete() {
                if (done) return;
                done = true;
                body.onComplete();
            }
        };
    }

    @FunctionalInterface
    interface RequestTransport {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler);
    }

    private static final class ResponseTooLargeException extends IOException { }
}
