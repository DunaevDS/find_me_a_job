package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZarplataSourceTest {
    private static final String BASE = "https://tyumen.zarplata.ru/search/vacancy?text=java&page=0";

    @Test
    void parsesCardWithCompoundDataQa() {
        String html = """
                <html><body>
                <article data-qa="vacancy-serp__vacancy vacancy-serp-item_clickme">
                  <div id="140885674" class="vacancy-card--abc">
                    <div class="vacancy-info--abc">
                      <span class="vacancy-name-wrapper--abc">
                        <a data-qa="serp-item__title"
                           href="https://tyumen.zarplata.ru/vacancy/140885674?hhtmFrom=vacancy_search_list">
                          <span data-qa="serp-item__title-text">Middle Java-разработчик</span>
                        </a>
                      </span>
                      <div class="magritte-v-spacing___abc"></div>
                      <div>
                        <span><data value="4000">4 000</data> – <data value="5000">5 000 </data><data value="RUB">₽</data> за смену</span>
                      </div>
                      <div>
                        <span data-qa="vacancy-serp__vacancy-employer-text">ООО Иннострой</span>
                      </div>
                      <span data-qa="vacancy-serp__vacancy-address">Тюмень, р-н Калининский</span>
                      <div data-qa="vacancy-serp__vacancy_snippet_requirement">Java, Spring</div>
                    </div>
                  </div>
                </article>
                </body></html>
                """;

        List<Vacancy> result = ZarplataSource.parseHtml(html, BASE, "middle java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("zarplata", vacancy.source());
        assertEquals("140885674", vacancy.externalId());
        assertEquals("Middle Java-разработчик", vacancy.title());
        assertEquals("ООО Иннострой", vacancy.company());
        assertEquals("4 000 – 5 000 ₽", vacancy.salary());
        assertEquals("Тюмень, р-н Калининский", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://tyumen.zarplata.ru/vacancy/140885674", vacancy.url());
        assertEquals("middle java", vacancy.query());
        assertEquals("middle", vacancy.level());
        assertEquals("", vacancy.skills());
    }

    @Test
    void acceptsExactDataQaAndRelativeLinkAndDoesNotDeriveLevelFromQuery() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/42?from=list">Java Developer</a>
                </article>
                """;

        List<Vacancy> result = ZarplataSource.parseHtml(html, "https://tyumen.zarplata.ru/", "senior java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("42", vacancy.externalId());
        assertEquals("Java Developer", vacancy.title());
        assertEquals("", vacancy.salary());
        assertEquals("", vacancy.company());
        assertEquals("", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://tyumen.zarplata.ru/vacancy/42", vacancy.url());
        assertEquals("senior java", vacancy.query());
        assertEquals("\u2014", vacancy.level());
    }

    @Test
    void skipsForeignHostsAndMalformedCardsAndDeduplicatesIds() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://evil.example/vacancy/1">Foreign</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://zarplata.ru.evil.example/vacancy/2">Suffix Trap</a>
                </article>
                <article data-qa="vacancy-serp__vacancy"><div>No anchor</div></article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/abc">Bad id</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/10/">First</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/10?dup=1">Duplicate</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://tyumen.zarplata.ru/vacancy/11">Second</a>
                </article>
                """;

        List<Vacancy> result = ZarplataSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("10", "11"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("First", result.get(0).title());
    }

    @Test
    void returnsEmptyListWhenNoCardsPresent() {
        assertTrue(ZarplataSource.parseHtml("<html><body></body></html>", BASE, "java").isEmpty());
        assertTrue(ZarplataSource.parseHtml("", BASE, "java").isEmpty());
    }

    @Test
    void latePageErrorReturnsAlreadyCollectedVacanciesAndLogs() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (requests.size() == 1) return new SourceSupport.Response(200, card(801));
            throw new IOException("zarplata page 2 failed");
        };
        ZarplataSource source = new ZarplataSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tyumen.zarplata.ru/", 3, null), "java", "UA/1.0");

        assertEquals(List.of("801"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(uri -> "tyumen.zarplata.ru".equals(uri.getHost())));
        assertTrue(log.stream().anyMatch(line -> line.contains("возвращаем собранные вакансии")), log.toString());
    }

    @Test
    void firstPageErrorPropagates() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("zarplata page 1 failed");
        };
        ZarplataSource source = new ZarplataSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site("https://tyumen.zarplata.ru/", 2, null), "java", "UA/1.0"));
        assertNotNull(error.getMessage());
    }

    @Test
    void emptyFirstPageLogsWarningAndStopsPagination() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, "<html><body></body></html>");
        };
        ZarplataSource source = new ZarplataSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tyumen.zarplata.ru/", 5, null), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("карточек не найдено")), log.toString());
    }

    @Test
    void repeatedPageStopsPaginationAndBrokenCardIsLogged() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        String html = """
                <article data-qa="vacancy-serp__vacancy"><div>Broken card</div></article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/901">Java Developer</a>
                </article>
                """;
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, html);
        };
        ZarplataSource source = new ZarplataSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tyumen.zarplata.ru/", 5, null), "java", "UA/1.0");

        assertEquals(List.of("901"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size(), "повторная страница должна остановить пагинацию");
        assertEquals(2, log.stream().filter(line -> line.contains("пропущено некорректных карточек: 1")).count(), log.toString());
    }

    @Test
    void searchPassesConfiguredTimeoutSecondsToTransport() throws Exception {
        List<Duration> timeouts = new ArrayList<>();
        SourceSupport.Transport transport = new SourceSupport.Transport() {
            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept) {
                throw new AssertionError("3-arg не должен вызываться");
            }

            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept, Duration timeout) {
                timeouts.add(timeout);
                return new SourceSupport.Response(200, card(777));
            }
        };
        ZarplataSource source = new ZarplataSource(transport, message -> { });

        List<Vacancy> result = source.search(site("https://tyumen.zarplata.ru/", 1, 55), "java", "UA/1.0");

        assertEquals(List.of("777"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(List.of(Duration.ofSeconds(55)), timeouts);
    }

    private static AppConfig.Site site(String url, int maxPages, Integer timeoutSeconds) {
        return new AppConfig.Site("zarplata", true, url, null, null, maxPages, null, null, timeoutSeconds);
    }

    private static String card(int id) {
        return """
                <html><body>
                <article data-qa="vacancy-serp__vacancy vacancy-serp-item_clickme">
                  <a data-qa="serp-item__title" href="/vacancy/%d"><span data-qa="serp-item__title-text">Java %d</span></a>
                </article>
                </body></html>
                """.formatted(id, id);
    }
}
