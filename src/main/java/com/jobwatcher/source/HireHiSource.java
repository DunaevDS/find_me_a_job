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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static com.jobwatcher.source.SourceSupport.*;

public final class HireHiSource implements VacancySource {
    private static final String SOURCE = "hirehi";

    private final Transport transport;
    private final Consumer<String> log;

    public HireHiSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public HireHiSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    HireHiSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        return HtmlListingSearch.search(site, query, template, "HireHi", transport, log,
                (document, base, term, malformed) -> parse(document, base, term, malformed, template),
                document -> knownEmpty(document, template), status -> status == 404 || status == 410);
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return parse(Jsoup.parse(html, baseUrl), baseUrl, query, ignored -> { }, SourceTemplate.builtin(SOURCE));
    }

    private static List<Vacancy> parse(Document document, String baseUrl, String query,
                                       IntConsumer malformed, SourceTemplate template) {
        Map<String, Vacancy> vacancies = new LinkedHashMap<>();
        int index = 0;
        for (Element card : template.elements(document, "cardSelector")) {
            index++;
            Element anchor = template.element(card, "anchorSelector");
            if (anchor == null) {
                malformed.accept(index);
                continue;
            }
            String id = template.field(card, "id");
            String anchorId = template.field(anchor, "anchorId");
            Link link = template.vacancyLink(baseUrl, template.field(anchor, "href"));
            String title = template.field(card, "title");
            if (link == null || !id.equals(link.id()) || title.isEmpty()
                    || (anchor.hasAttr(template.value("fields.anchorId.attribute", "data-id")) && !id.equals(anchorId))) {
                malformed.accept(index);
                continue;
            }

            String company = template.field(card, "company");
            String salary = template.field(card, "salary");
            String noSalary = template.value("noSalaryText").toLowerCase(Locale.ROOT);
            if (!noSalary.isBlank() && salary.toLowerCase(Locale.ROOT).contains(noSalary)) salary = "";
            String level = Levels.detect(title, normalize(template.elements(card, "selectors.levels").text()));
            vacancies.putIfAbsent(id, new Vacancy(SOURCE, id, title, company, salary, "",
                    instant(template.field(card, "published")), link.url(), query, level, ""));
        }
        return List.copyOf(vacancies.values());
    }

    private static boolean knownEmpty(Document document, SourceTemplate template) {
        if (template.element(document, "cardSelector") != null) return false;
        String descriptionPrefix = template.value("emptyDescriptionPrefix");
        if (!descriptionPrefix.isBlank() && template.field(document, "description").startsWith(descriptionPrefix)) {
            return true;
        }
        String messagePrefix = template.value("emptyMessagePrefix");
        return !messagePrefix.isBlank() && template.elements(document, "selectors.emptyMessage").stream()
                .map(SourceSupport::text).anyMatch(message -> message.startsWith(messagePrefix));
    }
}
