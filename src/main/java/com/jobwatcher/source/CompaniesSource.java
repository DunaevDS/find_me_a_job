package com.jobwatcher.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.config.CompaniesConfigLoader;
import com.jobwatcher.config.CompaniesConfigLoader.Company;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import static com.jobwatcher.source.SourceSupport.*;

public final class CompaniesSource implements VacancySource {
    private static final String SOURCE = "companies";
    private static final Duration LISTING_TTL = Duration.ofSeconds(30);

    private final Transport transport;
    private final Consumer<String> log;
    private final CompanyListingCache<ListingKey, List<Card>> cache;

    public CompaniesSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    CompaniesSource(Transport transport, Consumer<String> log) {
        this(transport, log, LISTING_TTL, System::nanoTime);
    }

    CompaniesSource(Transport transport, Consumer<String> log, Duration ttl, LongSupplier clock) {
        this.transport = transport;
        this.log = log;
        this.cache = new CompanyListingCache<>(ttl, clock);
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        List<Vacancy> vacancies = new ArrayList<>();
        for (Company company : CompaniesConfigLoader.load(site.companiesFile())) {
            if (!company.enabled()) continue;
            if (Thread.interrupted()) throw new InterruptedException();
            String prefix = "[companies:" + company.id() + "] ";
            try {
                CompanyTemplate template = CompanyTemplate.load(company.template(), site.templatesDir());
                String search = normalize(query);
                URI uri = template.firstPage(company.url(), search);
                int pages = template.maxPages(company.maxPages());
                var key = new ListingKey(company.id(), uri, pages, site.timeoutSeconds(), template.cacheIdentity());
                List<Card> cards = cache.get(key, () -> fetch(template, uri, search, pages, site.timeoutSeconds(), prefix));
                for (Card card : cards) {
                    vacancies.add(card.vacancy(company, query));
                }
                log.accept(prefix + company.name() + ": «" + query + "»: найдено " + cards.size());
            } catch (IOException | RuntimeException ex) {
                log.accept(prefix + "Ошибка: " + company.name() + ": " + ex.getMessage());
            }
        }
        return List.copyOf(vacancies);
    }

    private List<Card> fetch(CompanyTemplate template, URI first, String query, int pages, Integer timeout, String prefix)
            throws IOException, InterruptedException {
        var cards = new LinkedHashMap<String, Card>();
        var visited = new HashSet<URI>();
        URI uri = first;
        for (int page = 1; uri != null && page <= pages && visited.add(uri); page++) {
            try {
                Response response = get(transport, uri, transport.settings().browserUserAgent(), "text/html", timeout);
                var document = Jsoup.parse(response.body(), uri.toString());
                int before = cards.size();
                int dropped = 0;
                for (var element : document.select(template.value("cardSelector"))) {
                    var link = template.link(element, uri);
                    String title = template.field(element, "title");
                    if (link == null || title.isBlank()) {
                        dropped++;
                        continue;
                    }
                    cards.putIfAbsent(link.id(), new Card(link, title, template.field(element, "company"),
                            template.field(element, "salary"), first(template.field(element, "city"), template.value("defaultCity")),
                            template.date(template.field(element, "published")),
                            Levels.detect(title, template.field(element, "level"), template.field(element, "description")),
                            template.field(element, "skills")));
                }
                if (dropped > 0) log.accept(prefix + "страница " + page + ": некорректных карточек " + dropped);
                if (cards.size() == before) {
                    if (page == 1) {
                        String empty = template.value("emptySelector");
                        if (empty.isBlank() || document.selectFirst(empty) == null) {
                            log.accept(prefix + "карточки не найдены: возможно, изменилась вёрстка или доступ ограничен");
                        }
                    }
                    break;
                }
                uri = page < pages ? template.nextPage(document, uri, first, query, page) : null;
            } catch (IOException ex) {
                if (cards.isEmpty()) throw ex;
                log.accept(prefix + "Ошибка: страница " + page + ": " + ex.getMessage() + "; возвращены собранные вакансии");
                break;
            }
        }
        return List.copyOf(cards.values());
    }

    private record ListingKey(String companyId, URI first, int pages, Integer timeout, JsonNode template) { }

    private record Card(Link link, String title, String company, String salary, String city, Instant date,
                        String level, String skills) {
        Vacancy vacancy(Company employer, String query) {
            return new Vacancy(SOURCE, employer.id() + ":" + link.id(), title, first(company, employer.name()),
                    salary, city, date, link.url(), query, level, skills);
        }
    }
}
