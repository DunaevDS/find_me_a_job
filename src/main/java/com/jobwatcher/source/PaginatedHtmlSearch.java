package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Predicate;

import static com.jobwatcher.source.SourceSupport.*;

final class PaginatedHtmlSearch {
    private PaginatedHtmlSearch() { }

    static List<Vacancy> search(Site site, String query, SourceTemplate template, IntFunction<URI> pageUri,
                                String sourceName, Transport transport, Consumer<String> log,
                                HtmlListingSearch.Parser parser, Predicate<Document> knownEmpty,
                                BiPredicate<Document, Integer> hasNext) throws IOException, InterruptedException {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int firstPage = HtmlListingSearch.firstPage(template);
        for (int index = 0, limit = template.maxPages(site); index < limit; index++) {
            int page = firstPage + index;
            URI uri = pageUri.apply(page);
            Response response;
            try {
                response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept(sourceName + ": страница " + page + ": " + ex.getMessage() + " (" + uri
                        + "); возвращаем собранные вакансии");
                break;
            }

            String baseUrl = uri.toString();
            Document document = Jsoup.parse(response.body(), baseUrl);
            List<Vacancy> vacancies = parser.parse(document, baseUrl, query, card ->
                    log.accept(sourceName + ": пропущена некорректная карточка №" + card + " (" + uri + ")"));
            if (vacancies.isEmpty()) {
                log.accept(sourceName + (knownEmpty.test(document) ? ": 0 вакансий по запросу"
                        : ": карточек не найдено — возможно, изменилась вёрстка или блокировка") + " (" + uri + ")");
                break;
            }
            int before = result.size();
            for (Vacancy vacancy : vacancies) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (result.size() == before || !hasNext.test(document, page)) break;
        }
        return List.copyOf(result.values());
    }
}
