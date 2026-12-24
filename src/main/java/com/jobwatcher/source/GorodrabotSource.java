package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.jobwatcher.source.SourceSupport.*;

public final class GorodrabotSource implements VacancySource {
    private static final String SOURCE = "gorodrabot";

    private final Transport transport;
    private final Consumer<String> log;

    public GorodrabotSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public GorodrabotSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    GorodrabotSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        Map<String, Vacancy> result = new LinkedHashMap<>();
        String baseUrl = first(site.url(), template.value("search.baseUrl"));
        String path = template.value("search.path");
        String queryParam = template.value("search.queryParam");
        String pageParam = template.value("search.pageParam");
        Map<String, String> parameters = template.parameters("search.parameters");
        parameters.put(queryParam, query);
        int maxPages = template.maxPages(site);
        int firstPage = template.number("search.firstPage", 1);
        boolean omitFirstPageParam = Boolean.parseBoolean(template.value("search.omitFirstPageParam", "true"));
        for (int offset = 0; offset < maxPages; offset++) {
            // Сайт перенаправляет p=1 на URL без p; вторая страница использует p=2.
            parameters.put(pageParam, offset == 0 && omitFirstPageParam ? null : Long.toString(firstPage + (long) offset));
            URI uri = listingUrl(baseUrl, path, parameters);
            Response response;
            try {
                response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept("ГородРабот: " + ex.getMessage() + " (" + uri + "); возвращаем собранные вакансии");
                break;
            }
            ParsedPage parsed = parsePage(response.body(), uri.toString(), query, template);
            if (parsed.broken() > 0) {
                log.accept("ГородРабот: пропущены карточки без корректной ссылки или заголовка: " + parsed.broken() + " (" + uri + ")");
            }
            if (offset == 0 && response.statusCode() == 200 && parsed.vacancies().isEmpty()) {
                log.accept("ГородРабот: карточек не найдено — возможно, изменилась вёрстка или блокировка (" + uri + ")");
            }
            int before = result.size();
            for (Vacancy vacancy : parsed.vacancies()) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (result.size() == before) break;
        }
        return List.copyOf(result.values());
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        SourceTemplate template = SourceTemplate.builtin(SOURCE);
        return parsePage(html, baseUrl, query, template).vacancies();
    }

    private static ParsedPage parsePage(String html, String baseUrl, String query, SourceTemplate template) {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int broken = 0;
        for (Element card : template.elements(Jsoup.parse(html, baseUrl), "cardSelector")) {
            Element anchor = template.element(card, "anchorSelector");
            String title = text(anchor);
            Link link = template.vacancyLink(baseUrl, template.field(anchor, "link"));
            if (title.isEmpty() || link == null) {
                broken++;
                continue;
            }

            String company = template.field(card, "company");
            String salary = template.field(card, "salary");
            String city = template.field(card, "city");
            String details = template.field(card, "details");
            result.putIfAbsent(link.id(), new Vacancy(SOURCE, link.id(), title, company, salary, city,
                    instant(template.field(card, "publishedAt")), link.url(), query,
                    Levels.detect(title, details), details));
        }
        return new ParsedPage(List.copyOf(result.values()), broken);
    }

    private record ParsedPage(List<Vacancy> vacancies, int broken) { }
}
