package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static com.jobwatcher.source.SourceSupport.*;

public final class LinkedinSource implements VacancySource {
    private static final String SOURCE = "linkedin";
    private static final String GUEST_PATH = "/jobs-guest/jobs/api/seeMoreJobPostings/search";

    private final Transport transport;
    private final Consumer<String> log;

    public LinkedinSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        // Не повторяем запросы после ограничения доступа и не следуем на страницы входа.
        this(httpTransport(guestClient(client), new HttpSettings(settings.defaultTimeoutSeconds(),
                settings.browserUserAgent(), 0, settings.retryDelayMs(), settings.maxResponseBytes(),
                settings.hhApiPauseSeconds())), log);
    }

    LinkedinSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    private static HttpClient guestClient(HttpClient client) {
        if (client.followRedirects() == HttpClient.Redirect.NEVER && client.cookieHandler().isEmpty()
                && client.authenticator().isEmpty()) return client;
        throw new IllegalArgumentException("LinkedIn: требуется HTTP-клиент без редиректов, cookies и аутентификации");
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        String baseUrl = first(site.url(), template.value("search.baseUrl"));
        String path = template.value("search.path");
        Map<String, String> parameters = template.parameters("search.parameters");
        parameters.put("keywords", query);
        String location = first(site.location()).strip();
        parameters.put("location", location.isEmpty() ? null : location);
        int pageSize = Math.clamp(template.number("search.pageSize", 25), 1, 25);
        Map<String, Vacancy> result = new LinkedHashMap<>();

        for (int page = 0, maxPages = template.maxPages(site); page < maxPages; page++) {
            long start = (long) page * pageSize;
            parameters.put("start", Long.toString(start));
            URI uri = guestUrl(baseUrl, path, parameters);
            ParsedPage parsed;
            try {
                Response response = guestPage(uri, site);
                Document document = Jsoup.parse(response.body(), uri.toString());
                if (template.element(document, "selectors.accessWall") != null) {
                    throw new IOException("гостевой поиск недоступен: страница входа или проверки");
                }
                parsed = parsePage(document, uri.toString(), query, template);
                if (page == 0 && !response.body().isBlank() && parsed.vacancies().isEmpty()
                        && template.element(document, "selectors.empty") == null) {
                    log.accept("LinkedIn: карточек не найдено — возможно, изменилась вёрстка или доступ ограничен");
                }
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept("LinkedIn: start=" + start + ": " + ex.getMessage() + "; возвращаем собранные вакансии");
                break;
            }
            if (parsed.broken() > 0) {
                log.accept("LinkedIn: start=" + start + ": пропущены карточки без корректной ссылки или заголовка: "
                        + parsed.broken());
            }
            int before = result.size();
            for (Vacancy vacancy : parsed.vacancies()) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (result.size() == before) break;
        }
        return List.copyOf(result.values());
    }

    private Response guestPage(URI uri, Site site) throws IOException, InterruptedException {
        try {
            return get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
        } catch (HttpStatusException ex) {
            int status = ex.statusCode();
            String reason = switch (status) {
                case 999 -> "сайт заблокировал гостевой запрос";
                case 429 -> "слишком много запросов к гостевому поиску";
                case 401, 403 -> "доступ к гостевому поиску запрещён";
                default -> status >= 300 && status < 400 ? "переход по редиректу не выполнен" : "ошибка гостевого поиска";
            };
            throw new IOException(ex.getMessage() + ": " + reason, ex);
        }
    }

    private static URI guestUrl(String baseUrl, String path, Map<String, String> parameters) throws IOException {
        if (!GUEST_PATH.equals(path)) {
            throw new IOException("LinkedIn: в шаблоне разрешён только публичный путь гостевого поиска");
        }
        try {
            URI base = URI.create(baseUrl);
            URI uri = listingUrl(baseUrl, path, parameters);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getRawUserInfo() == null
                    && base.getRawFragment() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    && (host.equals("linkedin.com") || host.endsWith(".linkedin.com"))
                    && GUEST_PATH.equals(uri.getRawPath())) return uri;
        } catch (IllegalArgumentException ex) {
            throw new IOException("LinkedIn: некорректный URL гостевого поиска", ex);
        }
        throw new IOException("LinkedIn: разрешён только публичный HTTPS endpoint гостевого поиска");
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return parsePage(Jsoup.parse(html, baseUrl), baseUrl, query, SourceTemplate.builtin(SOURCE)).vacancies();
    }

    private static ParsedPage parsePage(Document document, String baseUrl, String query, SourceTemplate template) {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int broken = 0;
        for (Element card : template.elements(document, "cardSelector")) {
            Element anchor = template.element(card, "anchorSelector");
            Link link = template.vacancyLink(baseUrl, template.field(anchor, "link"));
            String title = first(template.field(card, "title"), text(anchor));
            if (link == null || title.isEmpty()) {
                broken++;
                continue;
            }
            String published = template.field(card, "publishedAt");
            Instant publishedAt = instant(published);
            String details = template.field(card, "details");
            result.putIfAbsent(link.id(), new Vacancy(SOURCE, link.id(), title, template.field(card, "company"),
                    template.field(card, "salary"), template.field(card, "city"),
                    publishedAt == null ? instantDate(published) : publishedAt, link.url(), query,
                    Levels.detect(title), details));
        }
        return new ParsedPage(List.copyOf(result.values()), broken);
    }

    private record ParsedPage(List<Vacancy> vacancies, int broken) { }
}
