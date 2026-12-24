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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static com.jobwatcher.source.SourceSupport.*;

public final class SuperjobSource implements VacancySource {
    private static final String SOURCE = "superjob";

    private final Transport transport;
    private final Consumer<String> log;

    public SuperjobSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public SuperjobSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    SuperjobSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        Map<String, Vacancy> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        String baseUrl = first(site.url(), template.value("search.baseUrl"));
        String path = template.value("search.path");
        String queryParam = template.value("search.queryParam");
        String pageParam = template.value("search.pageParam");
        MarkupPatterns patterns = MarkupPatterns.from(template, site.city());
        Map<String, String> parameters = template.parameters("search.parameters");
        parameters.put(queryParam, query);
        int maxPages = template.maxPages(site);
        int firstPage = template.number("search.firstPage", 1);
        for (int offset = 0; offset < maxPages; offset++) {
            parameters.put(pageParam, Long.toString(firstPage + (long) offset));
            URI uri = listingUrl(baseUrl, path, parameters);
            Response response;
            try {
                response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", site.timeoutSeconds());
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept("SuperJob: " + ex.getMessage() + " (" + uri + "); возвращаем собранные вакансии");
                break;
            }
            ParsedPage parsed = parsePage(response.body(), uri.toString(), query, site.city(), template, patterns);
            if (parsed.broken() > 0) {
                log.accept("SuperJob: пропущены карточки без корректной ссылки или заголовка: " + parsed.broken() + " (" + uri + ")");
            }
            if (offset == 0 && response.statusCode() == 200 && parsed.ids().isEmpty()) {
                log.accept("SuperJob: карточек не найдено — возможно, изменилась вёрстка или блокировка (" + uri + ")");
            }
            for (Vacancy vacancy : parsed.vacancies()) result.putIfAbsent(vacancy.externalId(), vacancy);
            if (!seen.addAll(parsed.ids())) break;
        }
        return List.copyOf(result.values());
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query, String city) {
        SourceTemplate template = SourceTemplate.builtin(SOURCE);
        return parsePage(html, baseUrl, query, city, template, MarkupPatterns.from(template, city)).vacancies();
    }

    private static ParsedPage parsePage(String html, String baseUrl, String query, String city,
                                        SourceTemplate template, MarkupPatterns patterns) {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        Set<String> ids = new HashSet<>();
        String cityName = normalize(city);
        Pattern cityNamePattern = patterns.city();
        String regionalHost = regionalHost(URI.create(baseUrl).getHost(), template.values("allowedHosts"),
                template.values("link.nonRegionalSubdomains"));
        String excludedLocation = template.value("location.excludedPrefix").toLowerCase(Locale.ROOT);
        String preferredAnchor = template.value("selectors.preferredAnchor");
        int broken = 0;
        for (Element card : template.elements(Jsoup.parse(html, baseUrl), "cardSelector")) {
            String id = cardId(card, patterns.cardClass());
            if (id.isEmpty()) continue;

            Element titleAnchor = null;
            Link link = null;
            for (Element anchor : template.elements(card, "anchorSelector")) {
                if (text(anchor).isEmpty()) continue;
                Link candidate = template.vacancyLink(baseUrl, template.field(anchor, "link"));
                if (candidate == null || !id.equals(candidate.id())) continue;
                boolean titleLink = !preferredAnchor.isBlank() && anchor.is(preferredAnchor);
                if (titleAnchor == null || titleLink) {
                    titleAnchor = anchor;
                    link = candidate;
                }
                if (titleLink) break;
            }
            if (link == null) {
                broken++;
                continue;
            }
            ids.add(id);

            String location = "";
            boolean cityMatches = false;
            for (Element element : template.elements(card, "selectors.location")) {
                String label = text(element);
                if (!excludedLocation.isEmpty() && label.toLowerCase(Locale.ROOT).startsWith(excludedLocation)) continue;
                location = first(location, label);
                if (cityNamePattern != null && cityNamePattern.matcher(label).find()) {
                    location = label;
                    cityMatches = true;
                    break;
                }
            }
            if (cityNamePattern != null && !cityMatches) {
                if (!regionalHost.equalsIgnoreCase(URI.create(link.url()).getHost())) continue;
                location = first(location, cityName);
            }

            String title = text(titleAnchor);
            String details = template.field(card, "details");
            result.putIfAbsent(id, new Vacancy(SOURCE, id, title,
                    template.field(card, "company"), template.field(card, "salary"), location,
                    instant(template.field(card, "publishedAt")), link.url(), query,
                    Levels.detect(title, details), details));
        }
        return new ParsedPage(List.copyOf(result.values()), ids, broken);
    }

    private static String cardId(Element card, Pattern cardClass) {
        for (String className : card.classNames()) {
            var matcher = cardClass.matcher(className);
            if (matcher.matches()) return matcher.group(1);
        }
        return "";
    }

    private static String regionalHost(String host, List<String> domains, List<String> nonRegionalSubdomains) {
        if (host == null) return "";
        String name = host.toLowerCase(Locale.ROOT);
        for (String domain : domains) {
            String suffix = "." + domain.strip().toLowerCase(Locale.ROOT);
            if (!name.endsWith(suffix)) continue;
            String region = name.substring(0, name.length() - suffix.length());
            if (!region.isEmpty() && !nonRegionalSubdomains.contains(region) && !region.contains(".")) return name;
        }
        return "";
    }

    private record MarkupPatterns(Pattern cardClass, Pattern city) {
        private static MarkupPatterns from(SourceTemplate template, String city) {
            String name = normalize(city);
            Pattern cityPattern = name.isEmpty() ? null : Pattern.compile(
                    template.value("regex.city").replace("%s", Pattern.quote(name)));
            return new MarkupPatterns(template.pattern("regex.cardClass"), cityPattern);
        }
    }

    private record ParsedPage(List<Vacancy> vacancies, Set<String> ids, int broken) { }
}
