package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LinkedinSourceTest {
    private static final String BASE = "https://www.linkedin.com";
    private static final String PATH = "/jobs-guest/jobs/api/seeMoreJobPostings/search";

    @Test
    void parsesPublicGuestCardAndRemovesTracking() {
        String html = """
                <li><div class="base-card base-search-card job-search-card">
                  <a class="base-card__full-link" href="/jobs/view/senior-java-123/?trk=public_jobs#result">
                    <span class="sr-only">Accessible label</span>
                  </a>
                  <h3 class="base-search-card__title">Senior Java&nbsp; Developer</h3>
                  <h4 class="base-search-card__subtitle"><a>Acme</a></h4>
                  <span class="job-search-card__location">Berlin, Germany</span>
                  <span class="job-search-card__salary-info">€90,000</span>
                  <time class="job-search-card__listdate" datetime="2026-03-03">1 day ago</time>
                </div></li>
                """;

        List<Vacancy> vacancies = LinkedinSource.parseHtml(html, BASE + PATH, "java");

        assertEquals(1, vacancies.size());
        Vacancy vacancy = vacancies.getFirst();
        assertEquals("linkedin", vacancy.source());
        assertEquals("123", vacancy.externalId());
        assertEquals("Senior Java Developer", vacancy.title());
        assertEquals("Acme", vacancy.company());
        assertEquals("Berlin, Germany", vacancy.city());
        assertEquals("€90,000", vacancy.salary());
        assertEquals(Instant.parse("2026-03-02T21:00:00Z"), vacancy.publishedAt());
        assertEquals(BASE + "/jobs/view/senior-java-123", vacancy.url());
        assertEquals("java", vacancy.query());
        assertEquals("senior", vacancy.level());
        assertEquals("", vacancy.skills());
    }

    @Test
    void acceptsOnlyRecognizedJobLinksAndDeduplicatesById() {
        String html = card("https://de.linkedin.com/jobs/view/analyst-12?tracked=1", "First")
                + card("/jobs/view/12", "Duplicate")
                + card("//www.linkedin.com/jobs/view/13", "Second")
                + card("https://linkedin.com.evil.example/jobs/view/14", "Foreign suffix")
                + card("https://evil-linkedin.com/jobs/view/15", "Foreign prefix")
                + card("https://user@www.linkedin.com/jobs/view/16", "Credentials")
                + card("/jobs/search?currentJobId=17", "Not a vacancy")
                + card("javascript:alert(18)", "Wrong scheme")
                + card("/jobs/view/job-without-id", "No ID")
                + card("/jobs/view/19", " ");

        List<Vacancy> vacancies = LinkedinSource.parseHtml(html, BASE + PATH, "senior");

        assertEquals(List.of("12", "13"), ids(vacancies));
        assertEquals("First", vacancies.getFirst().title());
        assertEquals("https://de.linkedin.com/jobs/view/analyst-12", vacancies.getFirst().url());
        assertEquals("—", vacancies.getFirst().level());
        assertNull(vacancies.getFirst().publishedAt());
    }

    @Test
    void buildsEncodedGuestRequestsWithLocationAndStopsAtMaxPages() throws Exception {
        List<URI> requests = new ArrayList<>();
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> {
            assertEquals("text/html", accept);
            assertEquals(SourceSupport.BROWSER_USER_AGENT, userAgent);
            requests.add(uri);
            return new SourceSupport.Response(200, card(requests.size()));
        }, message -> { });

        List<Vacancy> vacancies = source.search(site(null, "  München, Germany  ", 3, null), "Java & C++", "JobWatcher");

        assertEquals(List.of("1", "2", "3"), ids(vacancies));
        assertEquals(List.of(0, 25, 50).stream().map(start ->
                BASE + PATH + "?keywords=Java%20%26%20C%2B%2B&location=M%C3%BCnchen%2C%20Germany&start=" + start)
                .toList(), requests.stream().map(URI::toString).toList());
    }

    @Test
    void omitsBlankLocationAndStopsOnEmptyPage() throws Exception {
        List<URI> requests = new ArrayList<>();
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(requests.size() == 1 ? 200 : 204,
                    requests.size() == 1 ? card(1) : "");
        }, message -> { });

        assertEquals(List.of("1"), ids(source.search(site(BASE + PATH + "?location=Old", " ", 5, null),
                "java", "JobWatcher")));
        assertEquals(List.of("keywords=java&start=0", "keywords=java&start=25"),
                requests.stream().map(URI::getRawQuery).toList());
    }

    @Test
    void stopsWhenPageHasNoNewIdsAndLogsBrokenCard() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        List<String> diagnostics = new ArrayList<>();
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> {
            requests.incrementAndGet();
            return new SourceSupport.Response(200, card(1) + card("/jobs/view/2", " "));
        }, diagnostics::add);

        assertEquals(List.of("1"), ids(source.search(site(null, null, 5, null), "java", "JobWatcher")));
        assertEquals(2, requests.get());
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("пропущены карточки")));
    }

    @Test
    void propagatesFirstPageFailureAndDoesNotContinue() {
        Map<Integer, String> messages = Map.of(302, "редиректу", 401, "доступ", 403, "доступ",
                429, "слишком много запросов", 500, "ошибка гостевого поиска", 999, "заблокировал гостевой запрос");
        messages.forEach((status, expected) -> {
            AtomicInteger requests = new AtomicInteger();
            LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> {
                requests.incrementAndGet();
                return new SourceSupport.Response(status, "");
            }, message -> { });

            IOException error = assertThrows(IOException.class,
                    () -> source.search(site(null, null, 5, null), "java", "JobWatcher"));
            assertEquals(status.intValue(), assertInstanceOf(SourceSupport.HttpStatusException.class, error.getCause()).statusCode());
            assertTrue(error.getMessage().contains(expected));
            assertEquals(1, requests.get());
        });
    }

    @Test
    void returnsCollectedJobsAfterLateRateLimit() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        List<String> diagnostics = new ArrayList<>();
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> requests.incrementAndGet() == 1
                ? new SourceSupport.Response(200, card(1)) : new SourceSupport.Response(429, ""), diagnostics::add);

        assertEquals(List.of("1"), ids(source.search(site(null, null, 5, null), "java", "JobWatcher")));
        assertEquals(2, requests.get());
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("HTTP 429")
                && line.contains("возвращаем собранные вакансии")));
    }

    @Test
    void detectsLoginHtmlAndRejectsNonGuestEndpoint() {
        AtomicInteger requests = new AtomicInteger();
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> {
            requests.incrementAndGet();
            return new SourceSupport.Response(200, "<form action='/checkpoint/challenge'></form>");
        }, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site(null, null, 5, null), "java", "JobWatcher"));
        assertTrue(error.getMessage().contains("страница входа или проверки"));
        for (String url : List.of(BASE + "/jobs/search", "https://linkedin.com.evil.example" + PATH,
                "http://www.linkedin.com" + PATH, "https://user@www.linkedin.com" + PATH)) {
            assertThrows(IOException.class, () -> source.search(site(url, null, 5, null), "java", "JobWatcher"));
        }
        assertEquals(1, requests.get());
    }

    @Test
    void honorsOverrideSelectorsAndWhitelist(@TempDir Path templatesDir) throws Exception {
        Files.writeString(templatesDir.resolve("linkedin.json"), """
                {"cardSelector": ".fixture", "anchorSelector": "a.fixture-link", "allowedHosts": ["de.linkedin.com"],
                 "fields": {"title": ".fixture-title"}}
                """);
        String html = """
                <article class="fixture"><a class="fixture-link" href="https://de.linkedin.com/jobs/view/12">Open</a>
                  <h3 class="fixture-title">Fixture title</h3><span class="job-search-card__snippet">Senior</span></article>
                <article class="fixture"><a class="fixture-link" href="https://www.linkedin.com/jobs/view/13">Open</a></article>
                """;
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> new SourceSupport.Response(200, html),
                message -> { });

        List<Vacancy> vacancies = source.search(site(null, null, 1, templatesDir), "java", "JobWatcher");

        assertEquals(List.of("12"), ids(vacancies));
        assertEquals("Fixture title", vacancies.getFirst().title());
        assertEquals("Senior", vacancies.getFirst().skills());
        assertEquals("—", vacancies.getFirst().level());
    }

    @Test
    void rejectsTemplateThatChangesPublicPath(@TempDir Path templatesDir) throws IOException {
        Files.writeString(templatesDir.resolve("linkedin.json"), """
                {"search": {"path": "/jobs/search"}}
                """);
        LinkedinSource source = new LinkedinSource((uri, userAgent, accept) -> fail("Не должен запрашивать сеть"),
                message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site(BASE + PATH, null, 1, templatesDir), "java", "JobWatcher"));
        assertTrue(error.getMessage().contains("в шаблоне"));
    }

    @Test
    void rejectsInjectedClientThatFollowsRedirects() {
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            assertThrows(IllegalArgumentException.class,
                    () -> new LinkedinSource(client, message -> { }, HttpSettings.defaults()));
        }
    }

    private static Site site(String url, String location, int maxPages, Path templatesDir) {
        return new Site("linkedin", true, url, null, null, maxPages, null, null, location, null, templatesDir, true);
    }

    private static String card(int id) {
        return card("/jobs/view/developer-" + id, "Developer " + id);
    }

    private static String card(String href, String title) {
        return """
                <div class="base-card"><a class="base-card__full-link" href="%s"></a>
                  <h3 class="base-search-card__title">%s</h3></div>
                """.formatted(href, title);
    }

    private static List<String> ids(List<Vacancy> vacancies) {
        return vacancies.stream().map(Vacancy::externalId).toList();
    }
}
