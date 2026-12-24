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
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static com.jobwatcher.source.SourceSupport.*;

public final class DreamjobSource implements VacancySource {
    private static final String SOURCE = "dreamjob";

    private final Transport transport;
    private final Consumer<String> log;

    public DreamjobSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public DreamjobSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    DreamjobSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        return HtmlListingSearch.search(site, query, template, "Dream Job", transport, log,
                (document, base, term, malformed) -> parse(document, base, term, malformed, template),
                document -> template.element(document, "selectors.empty") != null);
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
            Link link = template.vacancyLink(baseUrl, template.field(anchor, "href"));
            String title = template.field(card, "title");
            if (link == null || title.isEmpty()) {
                malformed.accept(index);
                continue;
            }

            String preview = template.field(card, "preview");
            String level = Levels.detect(title, preview, normalize(template.elements(card, "selectors.levels").text()));
            vacancies.putIfAbsent(link.id(), new Vacancy(SOURCE, link.id(), title,
                    template.field(card, "company"), template.field(card, "salary"),
                    template.field(card, "city"), null, link.url(), query, level, preview));
        }
        return List.copyOf(vacancies.values());
    }
}
