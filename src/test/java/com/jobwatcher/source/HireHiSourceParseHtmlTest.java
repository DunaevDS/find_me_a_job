package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HireHiSourceParseHtmlTest {
    private static final String BASE = "https://hirehi.ru/?search=java&page=2";

    @Test
    void parsesRealCardStructureWithNbspTitleAndIsoDate() {
        String html = """
                <div class="job-card-shell" data-ssr-card="1" data-id="431557">
                    <div class="job-card-rail">
                        <button type="button" class="job-card-action job-card-action--favorite"></button>
                    </div>
                    <a class="job-card"
                       href="/development/razrabotchik-java-dlia-kliringovykh-reshenii-431557?utm_source=list"
                       data-id="431557" data-category="development" data-listing-page-start="1">
                        <div class="job-card-header">
                            <div class="job-company-logo"><img src="/static/logo.webp" alt=""></div>
                            <div class="job-company-info">
                                <div class="job-company-name job-company-name--with-icon">
                                    <span class="job-company-name-text" title="Московская биржа">Московская биржа</span>
                                </div>
                            </div>
                            <div class="job-published-date" data-date="2026-12-24T08:33:29Z">сегодня</div>
                        </div>
                        <div class="job-card-body">
                            <div class="job-title">разработчик java для\u00A0клиринговых решений</div>
                            <div class="job-salary job-salary--empty" data-list-salary="зп не указана">
                                <span class="job-salary-value">зп не указана</span>
                            </div>
                            <div class="job-tags">
                                <div class="job-tag job-level">senior</div>
                                <div class="job-tag job-format format-remote-rf">удалённо по РФ</div>
                            </div>
                        </div>
                    </a>
                </div>
                """;

        List<Vacancy> result = HireHiSource.parseHtml(html, BASE, "middle java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("hirehi", vacancy.source());
        assertEquals("431557", vacancy.externalId());
        assertEquals("разработчик java для клиринговых решений", vacancy.title());
        assertEquals("Московская биржа", vacancy.company());
        assertEquals("", vacancy.salary());
        assertEquals("", vacancy.city());
        assertEquals(Instant.parse("2026-12-24T08:33:29Z"), vacancy.publishedAt());
        assertEquals("https://hirehi.ru/development/razrabotchik-java-dlia-kliringovykh-reshenii-431557", vacancy.url());
        assertEquals("middle java", vacancy.query());
        assertEquals("senior", vacancy.level());
        assertEquals("", vacancy.skills());
    }

    @Test
    void parsesSalaryFallbackCompanyAndDoesNotDeriveLevelFromQuery() {
        String html = """
                <div class="job-card-shell" data-id="431558">
                    <a class="job-card" href="/backend/java-developer-431558" data-id="431558">
                        <div class="job-title">Java Developer</div>
                        <div class="job-salary">
                            <span class="job-salary-value"> от 250 000
                                <span>₽</span> </span>
                        </div>
                        <span class="job-company-name-text">Fallback Company</span>
                        <div class="job-tag job-format format-office">офис</div>
                    </a>
                </div>
                """;

        List<Vacancy> result = HireHiSource.parseHtml(html, BASE, "senior java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("431558", vacancy.externalId());
        assertEquals("Java Developer", vacancy.title());
        assertEquals("Fallback Company", vacancy.company());
        assertEquals("от 250 000 ₽", vacancy.salary());
        assertEquals("", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://hirehi.ru/backend/java-developer-431558", vacancy.url());
        assertEquals("senior java", vacancy.query());
        assertEquals("\u2014", vacancy.level());
        assertEquals("", vacancy.skills());
    }

    @Test
    void treatsNotSpecifiedSalaryVariantsAsEmpty() {
        String html = """
                <div class="job-card-shell" data-id="501"><a class="job-card" data-id="501" href="/it/dev-501">
                  <div class="job-title">One</div><div class="job-salary-value">зп не указана</div></a></div>
                <div class="job-card-shell" data-id="502"><a class="job-card" data-id="502" href="/it/dev-502">
                  <div class="job-title">Two</div><div class="job-salary-value">ЗП НЕ УКАЗАНА</div></a></div>
                <div class="job-card-shell" data-id="503"><a class="job-card" data-id="503" href="/it/dev-503">
                  <div class="job-title">Three</div><div class="job-salary-value">Не указана</div></a></div>
                <div class="job-card-shell" data-id="504"><a class="job-card" data-id="504" href="/it/dev-504">
                  <div class="job-title">Four</div><div class="job-salary-value">180 000 ₽</div></a></div>
                <div class="job-card-shell" data-id="505"><a class="job-card" data-id="505" href="/it/dev-505">
                  <div class="job-title">Five</div></a></div>
                """;

        List<Vacancy> result = HireHiSource.parseHtml(html, BASE, "java");

        assertEquals(5, result.size());
        assertEquals("", result.get(0).salary());
        assertEquals("", result.get(1).salary());
        assertEquals("", result.get(2).salary());
        assertEquals("180 000 ₽", result.get(3).salary());
        assertEquals("", result.get(4).salary());
    }

    @Test
    void skipsBrokenCardsAndEnforcesHostWhitelistAndIdMatch() {
        String html = """
                <div class="job-card-shell" data-id="1"><div>No anchor</div></div>
                <div class="job-card-shell" data-id="2">
                  <a class="job-card" data-id="2" href="https://evil.example/development/foo-2"><div class="job-title">Foreign</div></a>
                </div>
                <div class="job-card-shell" data-id="3">
                  <a class="job-card" data-id="3" href="https://hirehi.ru.evil.example/development/foo-3"><div class="job-title">Suffix Trap</div></a>
                </div>
                <div class="job-card-shell" data-id="4">
                  <a class="job-card" data-id="4" href="https://attacker@hirehi.ru/development/foo-4"><div class="job-title">User Info</div></a>
                </div>
                <div class="job-card-shell" data-id="5">
                  <a class="job-card" data-id="5" href="/development/foo"><div class="job-title">Wrong Path</div></a>
                </div>
                <div class="job-card-shell" data-id="6">
                  <a class="job-card" data-id="6" href="/development/foo-7"><div class="job-title">Id Mismatch</div></a>
                </div>
                <div class="job-card-shell" data-id="8">
                  <a class="job-card" data-id="9" href="/development/foo-8"><div class="job-title">Anchor Id Mismatch</div></a>
                </div>
                <div class="job-card-shell" data-id="10">
                  <a class="job-card" data-id="10" href="/development/foo-10"><div class="job-title">   </div></a>
                </div>
                <div class="job-card-shell" data-id="11">
                  <a class="job-card" data-id="11" href="/development/foo-11/?utm=1"><div class="job-title">Valid Relative</div></a>
                </div>
                <div class="job-card-shell" data-id="12">
                  <a class="job-card" href="https://jobs.hirehi.ru/development/foo-12"><div class="job-title">Allowed Subdomain</div></a>
                </div>
                """;

        List<Vacancy> result = HireHiSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("11", "12"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("https://hirehi.ru/development/foo-11", result.get(0).url());
        assertEquals("https://jobs.hirehi.ru/development/foo-12", result.get(1).url());
    }

    @Test
    void deduplicatesIdsInParseHtmlKeepingFirstCard() {
        String html = """
                <div class="job-card-shell" data-id="20">
                  <a class="job-card" data-id="20" href="/it/foo-20"><div class="job-title">First</div></a>
                </div>
                <div class="job-card-shell" data-id="20">
                  <a class="job-card" data-id="20" href="/it/bar-20"><div class="job-title">Duplicate</div></a>
                </div>
                <div class="job-card-shell" data-id="21">
                  <a class="job-card" data-id="21" href="/it/foo-21"><div class="job-title">Second</div></a>
                </div>
                """;

        List<Vacancy> result = HireHiSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("20", "21"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("First", result.get(0).title());
        assertEquals("Second", result.get(1).title());
    }

    @Test
    void returnsEmptyListWhenNoCardsPresent() {
        String html = """
                <html><body>
                  <a class="job-card" href="/it/vacancy-1"><div class="job-title">Outside shell</div></a>
                  <div>Nothing</div>
                </body></html>
                """;
        assertTrue(HireHiSource.parseHtml(html, BASE, "java").isEmpty());
        assertTrue(HireHiSource.parseHtml("", BASE, "java").isEmpty());
    }

    @Test
    void searchPaginatesFromOneAndDeduplicatesStoppingOnRepeatedPage() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return switch (page(uri)) {
                case 1 -> new SourceSupport.Response(200, pageWithCards(100, 200));
                case 2 -> new SourceSupport.Response(200, pageWithCards(200, 300));
                default -> new SourceSupport.Response(200, pageWithCards(300));
            };
        };
        HireHiSource source = new HireHiSource(transport, message -> { });

        List<Vacancy> result = source.search(site(5, null), "java", "UA/1.0");

        assertEquals(List.of("100", "200", "300"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(3, requests.size());
        assertEquals("https://hirehi.ru/?search=java", requests.get(0).toString());
        assertEquals("https://hirehi.ru/?search=java&page=2", requests.get(1).toString());
        assertEquals("https://hirehi.ru/?search=java&page=3", requests.get(2).toString());
    }

    @Test
    void searchEncodesQueryHonorsMaxPagesTimeoutAndBrowserHeaders() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<Duration> timeouts = new ArrayList<>();
        List<String> userAgents = new ArrayList<>();
        List<String> accepts = new ArrayList<>();
        SourceSupport.Transport transport = new SourceSupport.Transport() {
            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept) {
                throw new AssertionError("Ожидается вызов с таймаутом");
            }

            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept, Duration timeout) {
                requests.add(uri);
                timeouts.add(timeout);
                userAgents.add(userAgent);
                accepts.add(accept);
                return new SourceSupport.Response(200, pageWithCards(100 + page(uri)));
            }
        };
        HireHiSource source = new HireHiSource(transport, message -> { });

        List<Vacancy> result = source.search(site(2, 45), "java разработчик", "UA/1.0");

        assertEquals(List.of("101", "102"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertEquals("hirehi.ru", requests.get(0).getHost());
        assertEquals("search=java разработчик", requests.get(0).getQuery());
        assertTrue(requests.get(0).getRawQuery().startsWith("search=java%20"), requests.get(0).toString());
        assertFalse(requests.get(0).getRawQuery().contains("page="), requests.get(0).toString());
        assertEquals("search=java разработчик&page=2", requests.get(1).getQuery());
        assertEquals(List.of(Duration.ofSeconds(45), Duration.ofSeconds(45)), timeouts);
        assertTrue(userAgents.stream().allMatch(SourceSupport.BROWSER_USER_AGENT::equals));
        assertTrue(accepts.stream().allMatch("text/html"::equals));
    }

    @Test
    void firstPageKnownEmptyByMetaDescriptionIsNormalAndStopsPagination() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        String html = """
                <html><head>
                  <meta name="description" content="0 вакансий по запросу «middle java разработчик». Зарплаты, грейды и форматы в карточках.">
                </head><body></body></html>
                """;
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, html);
        };
        HireHiSource source = new HireHiSource(transport, log::add);

        List<Vacancy> result = source.search(site(5, null), "middle java разработчик", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertEquals(1, log.size(), log.toString());
        assertTrue(log.get(0).contains("0 вакансий по запросу"), log.toString());
        assertFalse(log.get(0).contains("карточек не найдено"), log.toString());
    }

    @Test
    void firstPageKnownEmptyByVisibleMessageIsNormal() throws Exception {
        List<String> log = new ArrayList<>();
        String html = """
                <html><body>
                  <div class="no-results-message saved-filters-empty"><p>Войди, чтобы сохранять фильтры.</p></div>
                  <div class="no-results-message"><p>Вакансии не найдены.<br>Измени параметры поиска</p></div>
                </body></html>
                """;
        SourceSupport.Transport transport = (uri, userAgent, accept) -> new SourceSupport.Response(200, html);
        HireHiSource source = new HireHiSource(transport, log::add);

        List<Vacancy> result = source.search(site(5, null), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertTrue(log.stream().anyMatch(line -> line.contains("0 вакансий по запросу")), log.toString());
        assertFalse(log.stream().anyMatch(line -> line.contains("карточек не найдено")), log.toString());
    }

    @Test
    void savedFiltersEmptyBlockAloneIsNotKnownEmpty() throws Exception {
        List<String> log = new ArrayList<>();
        String html = """
                <html><body>
                  <div class="no-results-message saved-filters-empty"><p>Войди, чтобы сохранять фильтры.</p></div>
                </body></html>
                """;
        SourceSupport.Transport transport = (uri, userAgent, accept) -> new SourceSupport.Response(200, html);
        HireHiSource source = new HireHiSource(transport, log::add);

        assertTrue(source.search(site(5, null), "java", "UA/1.0").isEmpty());
        assertTrue(log.stream().anyMatch(line -> line.contains("карточек не найдено")), log.toString());
    }

    @Test
    void firstPageEmptyUnknownLayoutLogsWarningAndStopsPagination() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, "<html><body><div>No cards</div></body></html>");
        };
        HireHiSource source = new HireHiSource(transport, log::add);

        List<Vacancy> result = source.search(site(5, null), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("карточек не найдено")), log.toString());
    }

    @Test
    void emptyNextPageStopsPaginationWithoutWarning() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, page(uri) == 1
                    ? pageWithCards(301) : "<html><body></body></html>");
        };
        HireHiSource source = new HireHiSource(transport, log::add);

        List<Vacancy> result = source.search(site(4, null), "java", "UA/1.0");

        assertEquals(List.of("301"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void latePageErrorReturnsCollectedVacanciesAndLogs() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (page(uri) == 1) return new SourceSupport.Response(200, pageWithCards(701));
            throw new IOException("hirehi page 2 failed");
        };
        HireHiSource source = new HireHiSource(transport, log::add);

        List<Vacancy> result = source.search(site(3, null), "java", "UA/1.0");

        assertEquals(List.of("701"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("возвращаем собранные вакансии")), log.toString());
        assertTrue(log.stream().anyMatch(line -> line.contains("HireHi") && line.contains("страница 2")), log.toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 410})
    void latePageNotFoundOrGoneStopsPaginationWithoutWarning(int status) throws Exception {
        List<Integer> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            int page = page(uri);
            requests.add(page);
            return page == 1 ? new SourceSupport.Response(200, pageWithCards(701))
                    : new SourceSupport.Response(status, "");
        };
        HireHiSource source = new HireHiSource(transport, log::add);

        List<Vacancy> result = source.search(site(3, null), "java", "UA/1.0");

        assertEquals(List.of("701"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(List.of(1, 2), requests);
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void firstPageErrorPropagates() {
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("hirehi page 1 failed");
        };
        HireHiSource source = new HireHiSource(transport, log::add);

        IOException error = assertThrows(IOException.class,
                () -> source.search(site(2, null), "java", "UA/1.0"));

        assertNotNull(error.getMessage());
        assertTrue(log.isEmpty(), log.toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404, 410})
    void firstPageNonSuccessStatusPropagatesHttpStatusException(int status) {
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> new SourceSupport.Response(status, "");
        HireHiSource source = new HireHiSource(transport, log::add);

        SourceSupport.HttpStatusException error = assertThrows(SourceSupport.HttpStatusException.class,
                () -> source.search(site(2, null), "java", "UA/1.0"));

        assertEquals(status, error.statusCode());
        assertTrue(log.isEmpty(), log.toString());
    }

    private static AppConfig.Site site(int maxPages, Integer timeoutSeconds) {
        return new AppConfig.Site("hirehi", true, "https://hirehi.ru/", null, null, maxPages, null, null, timeoutSeconds);
    }

    private static int page(URI uri) {
        String query = uri.getRawQuery();
        if (query == null) return 1;
        Matcher matcher = Pattern.compile("(?:^|&)page=(\\d+)(?:&|$)").matcher(query);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 1;
    }

    private static String pageWithCards(int... ids) {
        StringBuilder html = new StringBuilder("<html><body>");
        for (int id : ids) {
            html.append("""
                    <div class="job-card-shell" data-ssr-card="1" data-id="%d">
                      <a class="job-card" data-id="%d" href="/it/vacancy-%d">
                        <div class="job-title">Java %d</div>
                      </a>
                    </div>
                    """.formatted(id, id, id, id));
        }
        html.append("</body></html>");
        return html.toString();
    }
}
