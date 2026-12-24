package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import org.jsoup.nodes.Element;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class SourceSupport {
    static final String BROWSER_USER_AGENT = HttpSettings.defaults().browserUserAgent();
    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    private static final Pattern WHITESPACE = Pattern.compile("[\\p{Z}\\s]+");
    private static final DateTimeFormatter COMPACT_OFFSET = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss[.SSS]XX", Locale.ROOT);

    private SourceSupport() { }

    @FunctionalInterface
    interface Transport {
        Response get(URI uri, String userAgent, String accept) throws IOException, InterruptedException;

        default Response get(URI uri, String userAgent, String accept, Duration timeout)
                throws IOException, InterruptedException {
            return get(uri, userAgent, accept);
        }

        default HttpSettings settings() {
            return HttpSettings.defaults();
        }
    }

    record Response(int statusCode, String body) { }

    static Transport httpTransport(HttpClient client) {
        return httpTransport(client, HttpSettings.defaults());
    }

    static Transport httpTransport(HttpClient client, HttpSettings settings) {
        return new Transport() {
            @Override
            public HttpSettings settings() {
                return settings;
            }

            @Override
            public Response get(URI uri, String userAgent, String accept) throws IOException, InterruptedException {
                return get(uri, userAgent, accept, Duration.ofSeconds(settings.defaultTimeoutSeconds()));
            }

            @Override
            public Response get(URI uri, String userAgent, String accept, Duration timeout)
                    throws IOException, InterruptedException {
                return sendWithRetry(client, uri, userAgent, accept, timeout, settings);
            }
        };
    }

    static Response get(Transport transport, URI uri, String userAgent, String accept)
            throws IOException, InterruptedException {
        return get(transport, uri, userAgent, accept, null);
    }

    static Response get(Transport transport, URI uri, String userAgent, String accept, Integer timeoutSeconds)
            throws IOException, InterruptedException {
        Duration timeout = Duration.ofSeconds(timeoutSeconds == null
                ? transport.settings().defaultTimeoutSeconds() : timeoutSeconds);
        Response response = transport.get(uri, userAgent, accept, timeout);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new HttpStatusException(response.statusCode(), uri);
        }
        return response;
    }

    private static Response sendWithRetry(HttpClient client, URI uri, String userAgent, String accept,
                                          Duration timeout, HttpSettings settings)
            throws IOException, InterruptedException {
        for (int retriesLeft = settings.retries(); ; retriesLeft--) {
            try {
                Response response = send(client, uri, userAgent, accept, timeout, settings.maxResponseBytes());
                if (retriesLeft <= 0 || !retryableStatus(response.statusCode())) return response;
            } catch (IOException ex) {
                if (retriesLeft <= 0 || ex instanceof ResponseTooLargeException || ex instanceof SSLException) throw ex;
            }
            Thread.sleep(settings.retryDelayMs());
        }
    }

    private static boolean retryableStatus(int status) {
        return status == 408 || status == 429 || status >= 500 && status <= 599 && status != 501 && status != 505;
    }

    private static Response send(HttpClient client, URI uri, String userAgent, String accept, Duration timeout,
                                 int maxResponseBytes)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout)
                .header("User-Agent", userAgent).header("Accept", accept).GET().build();
        long start = System.nanoTime();
        var exchange = client.sendAsync(request, info -> new LimitedBodySubscriber(maxResponseBytes));
        HttpResponse<String> response;
        try {
            long remaining = timeout.toNanos() - (System.nanoTime() - start);
            response = exchange.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            exchange.cancel(true);
            throw new HttpTimeoutException("Таймаут HTTP (" + uri.getHost() + uri.getPath() + ")");
        } catch (InterruptedException ex) {
            exchange.cancel(true);
            throw ex;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException io) throw io;
            throw new IOException("Ошибка HTTP (" + uri.getHost() + uri.getPath() + ")", ex.getCause());
        }
        return new Response(response.statusCode(), response.body());
    }

    private static final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<String> {
        private final HttpResponse.BodySubscriber<String> delegate =
                HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        private int remaining;
        private Flow.Subscription subscription;

        private LimitedBodySubscriber(int limit) {
            remaining = limit;
        }

        @Override
        public CompletionStage<String> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > remaining) {
                    delegate.onError(new ResponseTooLargeException());
                    subscription.cancel();
                    return;
                }
                remaining -= buffer.remaining();
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }

        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }

    private static final class ResponseTooLargeException extends IOException {
        private ResponseTooLargeException() {
            super("Превышен лимит размера тела HTTP-ответа (maxResponseBytes)");
        }
    }

    static final class HttpStatusException extends IOException {
        private final int statusCode;

        HttpStatusException(int statusCode, URI uri) {
            super("HTTP " + statusCode + " (" + uri.getHost() + uri.getPath() + ")");
            this.statusCode = statusCode;
        }

        int statusCode() {
            return statusCode;
        }
    }

    static URI listingUrl(String baseUrl, String defaultPath, Map<String, String> parameters) {
        URI base = URI.create(baseUrl);
        String path = base.getRawPath();
        if (path == null || path.isEmpty() || path.equals("/")) path = defaultPath;
        String existing = base.getRawQuery();
        String preserved = existing == null ? "" : Arrays.stream(existing.split("&"))
                .filter(param -> !param.isEmpty() && !parameters.containsKey(param.split("=", 2)[0]))
                .collect(Collectors.joining("&"));
        String search = parameters.entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        String query = preserved.isEmpty() ? search : preserved + (search.isEmpty() ? "" : "&" + search);
        return URI.create(base.getScheme() + "://" + base.getRawAuthority() + path + (query.isEmpty() ? "" : "?" + query));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static int maxPages(int configured) {
        return configured > 0 ? configured : 2;
    }

    static String text(Element element) {
        return element == null ? "" : normalize(element.text());
    }

    static String normalize(String value) {
        return value == null ? "" : WHITESPACE.matcher(value).replaceAll(" ").strip();
    }

    static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    static Instant instant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value, COMPACT_OFFSET).toInstant();
            } catch (DateTimeParseException invalid) {
                return null;
            }
        }
    }

    static Instant instantDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.strip()).atStartOfDay(MOSCOW).toInstant();
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    static Link vacancyLink(String baseUrl, String href, String domain, Pattern pathPattern) {
        if (href == null || href.isBlank()) return null;
        try {
            URI resolved = URI.create(baseUrl).resolve(href);
            if (resolved.getHost() == null || resolved.getUserInfo() != null
                    || !("https".equalsIgnoreCase(resolved.getScheme()) || "http".equalsIgnoreCase(resolved.getScheme()))) {
                return null;
            }
            String host = resolved.getHost().toLowerCase(Locale.ROOT);
            if (!host.equals(domain) && !host.endsWith("." + domain)) return null;
            var path = pathPattern.matcher(resolved.getPath());
            if (!path.matches()) return null;
            String canonicalPath = resolved.getRawPath().replaceFirst("/$", "");
            String canonical = URI.create(resolved.getScheme() + "://" + resolved.getRawAuthority() + canonicalPath).toASCIIString();
            return new Link(path.group(1), canonical);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    record Link(String id, String url) { }
}
