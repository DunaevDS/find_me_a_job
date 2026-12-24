package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VacarioSourceTest {
    private static final String BASE = "https://vacario.ru";
    private static final String FRAGMENT = BASE + "/api/v1/vacancies/fragment";
    private static final String CARD = card("/development/java-developer-55257");
    // HEAD с rel=next без q не подходит для продолжения поиска.
    private static final String HEAD = "<head><link rel='next' href='https://vacario.ru/?page=2'></head>";
    private static final String NEXT = """
            <nav class="pagination">
              <a class="page-btn" data-pg-action="next" href="/?q=Java&amp;page_size=24&amp;page=2">→</a>
            </nav>
            """;

    @Test
    void parsesListingFieldsWithoutUsingSourceCategoryAsConfiguredCategory() {
        String rows = card("/development/java-developer-55257/?utm_source=list")
                + card("https://other.example/development/another-job-55258");
        var vacancies = VacarioSource.parseHtml(page(rows, ""), BASE + "/?q=Java", "Java");

        assertEquals(1, vacancies.size());
        var vacancy = vacancies.getFirst();
        assertEquals("vacario", vacancy.source());
        assertEquals("55257", vacancy.externalId());
        assertEquals("Java-разработчик", vacancy.title());
        assertEquals("Пример", vacancy.company());
        assertEquals("Москва, Казань", vacancy.city());
        assertEquals("middle", vacancy.level());
        assertEquals("от 150 000 ₽; 200 000 руб.", vacancy.salary());
        assertEquals("", vacancy.skills());
        assertEquals(Instant.parse("2026-12-21T23:07:03.026Z"), vacancy.publishedAt());
        assertEquals(BASE + "/development/java-developer-55257", vacancy.url());
        assertEquals("Java", vacancy.query());
        assertNull(vacancy.category());
    }

    @Test
    void preservesSearchOnLaterPagesAndIgnoresUnfilteredHeadLink() throws Exception {
        List<URI> requests = new ArrayList<>();
        var source = new VacarioSource((uri, userAgent, accept) -> {
            requests.add(uri);
            assertEquals(SourceSupport.BROWSER_USER_AGENT, userAgent);
            return new SourceSupport.Response(200, requests.size() == 1 ? page(CARD, NEXT)
                    : HEAD + page(CARD + card("/qa/java-qa-55258"), ""));
        }, message -> fail(message));

        var vacancies = source.search(site(4), "Java Kotlin", "JobWatcher/Test");

        assertEquals(List.of("55257", "55258"), vacancies.stream().map(Vacancy::externalId).toList());
        assertEquals(List.of(URI.create(FRAGMENT + "?page_size=48&q=Java%20Kotlin&page=1"),
                URI.create(FRAGMENT + "?page_size=48&q=Java%20Kotlin&page=2")), requests);
    }

    @Test
    void usesDefaultPageSizeAndTotalPagesWithoutNextLink() throws Exception {
        List<URI> requests = new ArrayList<>();
        String totalPages = "<form class='page-goto-form' data-total-pages='2'></form>";
        var source = new VacarioSource((uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, requests.size() == 1 ? page(CARD, totalPages)
                    : page(card("/development/other-java-55258"), totalPages + NEXT));
        }, message -> fail(message));
        var site = new Site("vacario", true, BASE, null, null, 4);

        assertEquals(2, source.search(site, "Java", "JobWatcher/Test").size());
        assertEquals(List.of(URI.create(FRAGMENT + "?q=Java&page_size=24&page=1"),
                URI.create(FRAGMENT + "?q=Java&page_size=24&page=2")), requests);
    }

    @Test
    void obeysPageLimitEvenIfNextLinkExists() throws Exception {
        List<URI> requests = new ArrayList<>();
        var source = new VacarioSource((uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, page(CARD, NEXT));
        }, message -> fail(message));

        assertEquals(1, source.search(site(1), "Java", "JobWatcher/Test").size());
        assertEquals(1, requests.size());
    }

    @Test
    void returnsCollectedVacanciesWhenNextPageIsBlockedAndDoesNotRetry() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        var source = new VacarioSource((uri, userAgent, accept) -> {
            requests.add(uri);
            return requests.size() == 1 ? new SourceSupport.Response(200, page(CARD, NEXT))
                    : new SourceSupport.Response(403, "");
        }, log::add);

        assertEquals(1, source.search(site(4), "Java", "JobWatcher/Test").size());
        assertEquals(2, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("HTTP 403")));
    }

    @Test
    void distinguishesEmptyListingFromUnexpectedHtml() throws Exception {
        List<String> log = new ArrayList<>();
        var source = new VacarioSource((uri, userAgent, accept) -> new SourceSupport.Response(200,
                uri.getQuery().contains("q=empty") ? "<div id='results-area' data-total='0'></div>" : "<h1>Oops</h1>"),
                log::add);

        assertTrue(source.search(site(4), "empty", "JobWatcher/Test").isEmpty());
        assertTrue(source.search(site(4), "unexpected", "JobWatcher/Test").isEmpty());
        assertTrue(log.get(0).contains("0 вакансий"));
        assertTrue(log.get(1).contains("карточек не найдено"));
    }

    private static Site site(int maxPages) {
        return new Site("vacario", true, BASE + "?page_size=48&q=old&page=17", null, null, maxPages);
    }

    private static String page(String rows, String pagination) {
        return "<div id='results-area' data-total='42'><div class='list'>" + rows + "</div>" + pagination + "</div>";
    }

    private static String card(String path) {
        return """
                <a class="row" href="%s">
                  <div class="row-header">
                    <time datetime="2026-12-21T23:07:03.026000+00:00" class="days-text">2 дня назад</time>
                  </div>
                  <div class="row-body">
                    <div class="row-title">Java-разработчик</div>
                    <div class="row-subtitle">Пример</div>
                    <div class="row-meta">
                      <span class="tag tag-level">Middle</span><span class="tag">Удаленно</span>
                      <span class="tag">Москва</span><span class="tag tag-relocation">Релокация</span>
                      <span class="tag">от 150&nbsp;000 ₽</span><span class="tag">Казань</span>
                      <span class="tag tag-salary">200 000 руб.</span><span class="tag">Москва</span>
                    </div>
                  </div>
                </a>
                """.formatted(path);
    }
}
