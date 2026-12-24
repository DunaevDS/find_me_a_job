package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.jobwatcher.source.SourceSupport.*;

public final class VacarioSource implements VacancySource {
    private static final String SOURCE = "vacario";

    private final Transport transport;
    private final Consumer<String> log;

    public VacarioSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public VacarioSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    VacarioSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        return PaginatedHtmlSearch.search(site, query, template,
                page -> HtmlListingSearch.pageUri(site, template, query, page), "Vacario", transport, log,
                (document, base, term, malformed) -> parse(document, base, term, malformed, template),
                document -> template.element(document, "selectors.empty") != null,
                (document, page) -> hasNext(document, page, template));
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return parse(Jsoup.parse(html, baseUrl), baseUrl, query, ignored -> { }, SourceTemplate.builtin(SOURCE));
    }

    private static boolean hasNext(Document document, int page, SourceTemplate template) {
        String total = template.field(document, "totalPages");
        if (!total.isEmpty()) {
            try {
                int pages = Integer.parseInt(total);
                if (pages >= 0) return (long) page - HtmlListingSearch.firstPage(template) + 1 < pages;
            } catch (NumberFormatException ignored) {
                // Если счётчик повреждён, проверяем кнопку пагинации выдачи.
            }
        }
        return template.element(document, "selectors.next") != null;
    }

    private static List<Vacancy> parse(Document document, String baseUrl, String query,
                                       IntConsumer malformed, SourceTemplate template) {
        List<Vacancy> vacancies = new ArrayList<>();
        Set<String> nonLocations = template.values("nonLocations").stream()
                .map(value -> value.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        Pattern money = template.pattern("regex.money");
        String salaryTag = template.value("selectors.salaryTag");
        int index = 0;
        for (Element card : template.elements(document, "cardSelector")) {
            index++;
            Link link = template.vacancyLink(baseUrl, template.field(card, "href"));
            String title = template.field(card, "title");
            if (link == null || title.isEmpty()) {
                malformed.accept(index);
                continue;
            }

            var tags = template.elements(card, "selectors.tags");
            String salary = tags.stream().filter(tag -> isSalary(tag, salaryTag, money)).map(SourceSupport::text)
                    .filter(tag -> !tag.isEmpty()).distinct().collect(Collectors.joining("; "));
            String city = tags.stream().filter(tag -> !isSalary(tag, salaryTag, money)).map(SourceSupport::text)
                    .filter(tag -> !tag.isEmpty() && !nonLocations.contains(tag.toLowerCase(Locale.ROOT)))
                    .distinct().collect(Collectors.joining(", "));
            String level = Levels.detect(template.field(card, "level"), title);
            vacancies.add(new Vacancy(SOURCE, link.id(), title, template.field(card, "company"), salary, city,
                    instant(template.field(card, "published")), link.url(), query, level, ""));
        }
        return List.copyOf(vacancies);
    }

    private static boolean isSalary(Element tag, String selector, Pattern money) {
        return (!selector.isBlank() && tag.is(selector)) || (money != null && money.matcher(text(tag)).find());
    }
}
