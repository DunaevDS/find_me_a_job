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
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.jobwatcher.source.SourceSupport.*;

public final class WorkaemSource implements VacancySource {
    private static final String SOURCE = "workaem";

    private final Transport transport;
    private final Consumer<String> log;

    public WorkaemSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public WorkaemSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    WorkaemSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        return PaginatedHtmlSearch.search(site, query, template,
                page -> HtmlListingSearch.pageUri(site, template, query, page), "Workaem", transport, log,
                (document, base, term, malformed) -> parse(document, base, term, malformed, template),
                document -> template.element(document, "selectors.empty") != null,
                (document, page) -> template.element(document, "selectors.next") != null);
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return parse(Jsoup.parse(html, baseUrl), baseUrl, query, ignored -> { }, SourceTemplate.builtin(SOURCE));
    }

    private static List<Vacancy> parse(Document document, String baseUrl, String query,
                                       IntConsumer malformed, SourceTemplate template) {
        List<Vacancy> vacancies = new ArrayList<>();
        String cards = template.value("cardSelector");
        String selector = Stream.of(cards, template.value("selectors.standaloneCards"))
                .filter(value -> !value.isBlank()).collect(Collectors.joining(", "));
        if (selector.isEmpty()) return List.of();
        var cardId = template.pattern("regex.cardId");
        int index = 0;
        for (Element card : document.select(selector)) {
            boolean standalone = card.normalName().equals("a");
            if (standalone && !cards.isBlank() && card.parent() != null && card.parent().closest(cards) != null) continue;
            index++;
            var id = cardId == null ? null : cardId.matcher(card.id());
            Element anchor = standalone ? card : template.element(card, "anchorSelector");
            Link link = template.vacancyLink(baseUrl, template.field(anchor, "href"));
            String title = template.field(anchor, "title");
            if (link == null || title.isEmpty()) {
                malformed.accept(index);
                continue;
            }

            String company = template.field(card, "company");
            String salary = statedSalary(card, template);
            String city = template.field(card, "city");
            String level = Levels.detect(normalize(template.elements(card, "selectors.levels").text()), title);
            String skills = normalize(template.elements(card, "selectors.skills").text());
            vacancies.add(new Vacancy(SOURCE, id != null && id.groupCount() > 0 && id.matches() ? id.group(1) : link.id(),
                    title, company, salary, city, null, link.url(), query, level, skills));
        }
        return List.copyOf(vacancies);
    }

    private static String statedSalary(Element card, SourceTemplate template) {
        String excludedSelector = template.value("selectors.estimatedSalary");
        String excludedPrefix = template.value("estimatedSalaryPrefix");
        String excludedText = template.value("estimatedSalaryText").toLowerCase(Locale.ROOT);
        return template.elements(card, "selectors.salary").stream()
                .filter(salary -> excludedSelector.isBlank() || (!salary.is(excludedSelector)
                        && template.element(salary, "selectors.estimatedSalary") == null))
                .map(SourceSupport::text)
                .filter(value -> !value.isEmpty() && (excludedPrefix.isBlank() || !value.startsWith(excludedPrefix))
                        && (excludedText.isBlank() || !value.toLowerCase(Locale.ROOT).contains(excludedText)))
                .findFirst().orElse("");
    }
}
