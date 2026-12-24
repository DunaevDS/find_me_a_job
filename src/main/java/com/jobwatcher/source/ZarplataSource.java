package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.jobwatcher.source.SourceSupport.Transport;
import static com.jobwatcher.source.SourceSupport.first;
import static com.jobwatcher.source.SourceSupport.httpTransport;

public final class ZarplataSource implements VacancySource {
    private static final String SOURCE = "zarplata";

    private final Transport transport;
    private final Consumer<String> log;

    public ZarplataSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public ZarplataSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    ZarplataSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        // /vacancies?q показывает каталог без фильтра; форма поиска использует /search/vacancy?text.
        String baseUrl = URI.create(first(site.url(), template.value("search.baseUrl")))
                .resolve(template.value("search.path")).toString();
        Map<String, String> parameters = template.parameters("search.parameters");
        parameters.put(template.value("search.queryParam"), query);
        return HhMarkup.search(site, query, baseUrl, parameters,
                SOURCE, template, "Зарплата.ру", transport, log);
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return HhMarkup.parseHtml(html, baseUrl, query, SOURCE, SourceTemplate.builtin(SOURCE));
    }
}
