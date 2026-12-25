package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static com.jobwatcher.source.SourceSupport.*;

final class HhMarkup {
    private HhMarkup() { }

    static List<Vacancy> search(Site site, String query, String baseUrl, Map<String, String> searchParameters,
                                String source, SourceTemplate template, String label,
                                Transport transport, Consumer<String> log) throws IOException, InterruptedException {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        Map<String, String> parameters = new LinkedHashMap<>(searchParameters);
        String pageParam = template.value("search.pageParam");
        String defaultPath = template.value("search.path");
        MarkupPatterns patterns = MarkupPatterns.from(template);
        int maxPages = template.maxPages(site);
        int firstPage = template.number("search.firstPage", 0);
        for (int offset = 0; offset < maxPages; offset++) {
            parameters.put(pageParam, Long.toString(firstPage + (long) offset));
            URI uri = listingUrl(baseUrl, defaultPath, parameters);
            Response response;
            try {
                response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept(label + ": " + ex.getMessage() + " (" + uri + "); возвращаем собранные вакансии");
                break;
            }
            ParsedPage page = parsePage(response.body(), uri.toString(), query, source, template, patterns);
            if (page.malformedCount() > 0) {
                log.accept(label + ": пропущено некорректных карточек: " + page.malformedCount() + " (" + uri + ")");
            }
            List<Vacancy> vacancies = page.vacancies();
            // Пустая следующая страница — штатный конец выдачи.
            if (vacancies.isEmpty() && response.statusCode() == 200 && offset == 0) {
                log.accept(label + ": карточек не найдено — возможно, изменилась вёрстка или блокировка (" + uri + ")");
            }
            int before = result.size();
            for (Vacancy vacancy : vacancies) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (result.size() == before) break;
        }
        return List.copyOf(result.values());
    }

    static List<Vacancy> parseHtml(String html, String baseUrl, String query, String source, SourceTemplate template) {
        return parsePage(html, baseUrl, query, source, template, MarkupPatterns.from(template)).vacancies();
    }

    private static ParsedPage parsePage(String html, String baseUrl, String query, String source,
                                        SourceTemplate template, MarkupPatterns patterns) {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int malformedCount = 0;
        for (Element card : template.elements(Jsoup.parse(html, baseUrl), "cardSelector")) {
            Vacancy vacancy = parseCard(card, baseUrl, query, source, template, patterns);
            if (vacancy == null) malformedCount++;
            else result.putIfAbsent(vacancy.externalId(), vacancy);
        }
        return new ParsedPage(List.copyOf(result.values()), malformedCount);
    }

    private record ParsedPage(List<Vacancy> vacancies, int malformedCount) { }

    private static Vacancy parseCard(Element card, String baseUrl, String query, String source,
                                     SourceTemplate template, MarkupPatterns patterns) {
        Element anchor = template.element(card, "anchorSelector");
        if (anchor == null) return null;
        var link = template.vacancyLink(baseUrl, template.field(anchor, "link"));
        String title = first(template.field(anchor, "title"), template.field(card, "title"), text(anchor));
        if (link == null || title.isEmpty()) return null;
        Element employer = template.element(card, "selectors.employer");
        String company = first(template.field(card, "company"),
                employer == null ? "" : template.field(employer, "employerLink"), text(employer));
        String city = template.field(card, "city");
        String metadata = template.field(card, "details");
        return new Vacancy(source, link.id(), title, company, htmlSalary(card, template, patterns), city, null, link.url(),
                query, Levels.detect(title, metadata), "");
    }

    private static String htmlSalary(Element card, SourceTemplate template, MarkupPatterns patterns) {
        for (Element explicit : template.elements(card, "selectors.compensation")) {
            String salary = matchSalary(text(explicit), patterns.salary());
            if (!salary.isEmpty()) return salary;
        }
        // Блок оплаты идёт после заголовка и отступа; сумма и валюта размечены элементами data.
        for (Element title : template.elements(card, "selectors.compensationHeader")) {
            Element spacing = title.nextElementSibling();
            if (spacing == null || !spacing.is(template.value("selectors.compensationSpacing"))) continue;
            Element compensation = spacing.nextElementSibling();
            if (compensation == null || !compensation.is(template.value("selectors.compensationBlock"))
                    || compensation.children().isEmpty()) continue;
            Element amount = compensation.child(0);
            if (!amount.is(template.value("selectors.compensationAmount"))
                    || !hasCompensationData(amount, template, patterns)) continue;
            String salary = matchSalary(text(amount), patterns.salary());
            if (!salary.isEmpty()) return salary;
        }
        return "";
    }

    private static boolean hasCompensationData(Element amount, SourceTemplate template, MarkupPatterns patterns) {
        boolean number = false;
        for (Element child : amount.children()) {
            if (!child.is(template.value("selectors.compensationData"))) continue;
            String value = child.attr(template.value("salary.dataAttribute"));
            if (patterns.dataAmount().matcher(value).matches()) number = true;
            else if (number && patterns.currencyCode().matcher(value).matches()) return true;
        }
        return false;
    }

    private static String matchSalary(String value, Pattern salary) {
        var match = salary.matcher(value);
        return match.find() ? match.group() : "";
    }

    private record MarkupPatterns(Pattern dataAmount, Pattern currencyCode, Pattern salary) {
        private static MarkupPatterns from(SourceTemplate template) {
            return new MarkupPatterns(template.pattern("regex.dataAmount"), template.pattern("regex.currencyCode"),
                    template.pattern("regex.salary"));
        }
    }
}
