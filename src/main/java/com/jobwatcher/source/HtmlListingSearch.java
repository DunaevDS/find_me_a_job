package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

import static com.jobwatcher.source.SourceSupport.*;

final class HtmlListingSearch {
    private HtmlListingSearch() { }

    static int firstPage(SourceTemplate template) {
        return Math.clamp(template.number("listing.firstPage", 1), 0, Integer.MAX_VALUE - 50);
    }

    @FunctionalInterface
    interface Parser {
        List<Vacancy> parse(Document document, String baseUrl, String query, IntConsumer malformed);
    }

    static URI pageUri(Site site, SourceTemplate template, String query, int page) {
        String siteUrl = site.url();
        String path = template.value("listing.path", "/");
        URI base = URI.create(siteUrl);
        String rawQuery = base.getRawQuery();
        if (Boolean.parseBoolean(template.value("listing.replacePath"))) {
            siteUrl = base.getScheme() + "://" + base.getRawAuthority() + path
                    + (rawQuery == null ? "" : "?" + rawQuery);
        }
        var parameters = template.parameters("listing.parameters");
        String queryParameter = template.value("listing.queryParameter");
        if (!queryParameter.isBlank()) parameters.put(queryParameter, query);
        template.parameters("listing.defaultParameters").forEach((key, value) -> {
            if (rawQuery == null || Arrays.stream(rawQuery.split("&")).noneMatch(param -> param.startsWith(key + "="))) {
                parameters.putIfAbsent(key, value);
            }
        });
        String pageParameter = template.value("listing.pageParameter", "page");
        if (!pageParameter.isBlank()) {
            boolean includeFirstPage = Boolean.parseBoolean(template.value("listing.includeFirstPage"));
            parameters.put(pageParameter, page == firstPage(template) && !includeFirstPage ? null : Integer.toString(page));
        }
        return listingUrl(siteUrl, path, parameters);
    }

    static List<Vacancy> search(Site site, String query, SourceTemplate template,
                                String sourceName, Transport transport, Consumer<String> log,
                                Parser parser, Predicate<Document> knownEmpty)
            throws IOException, InterruptedException {
        return search(site, query, template, sourceName, transport, log, parser, knownEmpty, status -> false);
    }

    static List<Vacancy> search(Site site, String query, SourceTemplate template,
                                String sourceName, Transport transport, Consumer<String> log,
                                Parser parser, Predicate<Document> knownEmpty, IntPredicate paginationEndStatus)
            throws IOException, InterruptedException {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int firstPage = firstPage(template);
        for (int index = 0, limit = template.maxPages(site); index < limit; index++) {
            int page = firstPage + index;
            URI uri = pageUri(site, template, query, page);
            Response response;
            try {
                response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
            } catch (IOException ex) {
                if (index > 0 && ex instanceof HttpStatusException httpError
                        && paginationEndStatus.test(httpError.statusCode())) break;
                if (result.isEmpty()) throw ex;
                log.accept(sourceName + ": страница " + page + ": " + ex.getMessage() + " (" + uri
                        + "); возвращаем собранные вакансии");
                break;
            }

            String baseUrl = uri.toString();
            Document document = Jsoup.parse(response.body(), baseUrl);
            List<Vacancy> vacancies = parser.parse(document, baseUrl, query, card ->
                    log.accept(sourceName + ": пропущена некорректная карточка №" + card + " (" + uri + ")"));
            if (index == 0 && vacancies.isEmpty() && response.statusCode() == 200) {
                if (knownEmpty.test(document)) {
                    log.accept(sourceName + ": 0 вакансий по запросу (" + uri + ")");
                } else {
                    log.accept(sourceName + ": карточек не найдено — возможно, изменилась вёрстка или блокировка (" + uri + ")");
                }
            }
            int before = result.size();
            for (Vacancy vacancy : vacancies) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (result.size() == before) break;
        }
        return List.copyOf(result.values());
    }
}
