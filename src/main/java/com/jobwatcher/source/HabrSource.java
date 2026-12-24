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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.jobwatcher.source.SourceSupport.*;

public final class HabrSource implements VacancySource {
    private static final String SOURCE = "habr";

    private final Transport transport;
    private final Consumer<String> log;

    public HabrSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public HabrSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    HabrSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int firstPage = HtmlListingSearch.firstPage(template);
        for (int index = 0, limit = template.maxPages(site); index < limit; index++) {
            int page = firstPage + index;
            URI uri = HtmlListingSearch.pageUri(site, template, query, page);
            Response response;
            try {
                response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept("Хабр Карьера: " + ex.getMessage() + " (" + uri + "); возвращаем собранные вакансии");
                break;
            }
            List<Vacancy> vacancies = parse(response.body(), uri.toString(), query, template);
            // Предупреждаем только когда пуста сама первая страница: пустая следующая страница — штатный конец выдачи.
            if (vacancies.isEmpty() && response.statusCode() == 200 && result.isEmpty()) {
                log.accept("Хабр Карьера: карточек не найдено — возможно, изменилась вёрстка или блокировка (" + uri + ")");
            }
            int before = result.size();
            for (Vacancy vacancy : vacancies) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (result.size() == before) break;
        }
        return List.copyOf(result.values());
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return parse(html, baseUrl, query, SourceTemplate.builtin(SOURCE));
    }

    private static List<Vacancy> parse(String html, String baseUrl, String query, SourceTemplate template) {
        List<Vacancy> result = new ArrayList<>();
        for (Element card : template.elements(Jsoup.parse(html, baseUrl), "cardSelector")) {
            Element anchor = template.element(card, "anchorSelector");
            if (anchor == null) continue;
            String title = template.field(anchor, "title");
            var link = template.vacancyLink(baseUrl, template.field(anchor, "href"));
            if (link == null || title.isEmpty()) continue;

            String company = template.field(card, "company");
            Element meta = template.element(card, "selectors.meta");
            Set<String> grades = new LinkedHashSet<>();
            Set<String> cities = new LinkedHashSet<>();
            if (meta != null) {
                for (Element chip : template.elements(meta, "selectors.chips")) {
                    String label = first(text(template.element(chip, "selectors.chipLabels")), text(chip));
                    if (label.isEmpty()) continue;
                    if (hasIcon(chip, template, "grade")) grades.add(label);
                    else if (hasIcon(chip, template, "city")) cities.add(label);
                }
                if (grades.isEmpty() || cities.isEmpty()) {
                    var chips = template.elements(meta, "selectors.chipLabels");
                    boolean simpleMarkup = template.element(meta, "selectors.chipIcon") == null;
                    for (int i = 0; i < chips.size(); i++) {
                        String label = text(chips.get(i));
                        if (i == 0 && !Levels.detect(label).equals("—")) grades.add(label);
                        else if (simpleMarkup && !label.isEmpty()) cities.add(label);
                    }
                }
            }

            String salary = "";
            if (template.element(card, "selectors.noSalary") == null) {
                salary = template.field(card, "salary");
            }
            Set<String> skills = new LinkedHashSet<>();
            for (Element chip : template.elements(card, "selectors.skills")) {
                String label = text(chip);
                if (!label.isEmpty()) skills.add(label);
            }

            result.add(new Vacancy(SOURCE, link.id(), title, company, salary, String.join(", ", cities),
                    instant(template.field(card, "published")), link.url(), query,
                    Levels.detect(title, String.join(" ", grades)),
                    first(String.join(", ", skills), template.field(card, "skills"))));
        }
        return List.copyOf(result);
    }

    private static boolean hasIcon(Element chip, SourceTemplate template, String kind) {
        if (template.element(chip, "selectors." + kind + "Icon") != null) return true;
        String suffix = template.value(kind + "IconSuffix");
        if (suffix.isBlank()) return false;
        for (Element use : template.elements(chip, "selectors.svgUse")) {
            if (first(use.attr("href"), use.attr("xlink:href")).endsWith(suffix)) return true;
        }
        return false;
    }
}
