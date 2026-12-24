package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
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

class DreamjobSourceParseHtmlTest {
    private static final String BASE = "https://dreamjob.ru/vakansii?jbfrp%5Btext%5D=java&page=2";

    @Test
    void parsesRealCardStructureUsingPreviewAsSkillsAndLevelMetadata() {
        String preview = "Разработка на Java. Нужен senior-инженер с опытом Spring и Kafka.";
        String html = """
                <div class="vacancy-new vacancy-new__item "
                     data-event-show='{"event_name":"reached_scroll_depth","scenario":"jobboard"}'>
                    <a class="vacancy-new__main-link"
                       href="/employers/104286/vakansii/141058912?from=list"
                       data-href="/job-board/vacancy?vacancy_id=141058912"
                       data-pjax="0">
                        <h4 class="vacancy-new__heading">Программист Java</h4>
                        <div class="vacancy-new__salary">от 60 000
                            <span class="job-vacancy__currency">₽</span>
                        </div>
                        <div class="tags__item tags__item_new">Новая</div>
                        <div class="tags__item">От 3 до 6 лет</div>
                        <p class="vacancy-new__text-preview">%s</p>
                        <div class="vacancy-new__footer">
                            <div class="vacancy-new__footer-wrapper">
                                <div class="vacancy-new__employer">
                                    <span class="vacancy-new__employer-name">КОМИТАС</span>
                                    <span class="vacancy-new__employer-rating">4,5</span>
                                </div>
                                <div class="vacancy-new__city">Москва</div>
                                <div class="pressence_block">
                                    <span class="pressence_counter" data-id="141058912" data-subscribe="1"></span>
                                </div>
                            </div>
                            <div class="logo vacancy-new__employer-logo"></div>
                        </div>
                    </a>
                    <a id="button-response-modal-141058912"
                       class="job-board-show-modal-button bt bt--success"
                       href="javascript:void(0)"
                       data-url="/job-board/vacancy-modal?employer_id=104286&amp;vacancy_id=141058912">Откликнуться</a>
                </div>
                """.formatted(preview);

        List<Vacancy> result = DreamjobSource.parseHtml(html, BASE, "middle java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("dreamjob", vacancy.source());
        assertEquals("141058912", vacancy.externalId());
        assertEquals("Программист Java", vacancy.title());
        assertEquals("КОМИТАС", vacancy.company());
        assertEquals("от 60 000 ₽", vacancy.salary());
        assertEquals("Москва", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://dreamjob.ru/employers/104286/vakansii/141058912", vacancy.url());
        assertEquals("middle java", vacancy.query());
        assertEquals("senior", vacancy.level());
        assertEquals(preview, vacancy.skills());
    }

    @Test
    void includesSelectedCardNormalizesEmptySalaryAndDoesNotDeriveLevelFromQuery() {
        String html = """
                <div class="vacancy-new vacancy-new__item vacancy-new__item_selected">
                    <a class="vacancy-new__main-link" href="/employers/55/vakansii/777">
                        <h4 class="vacancy-new__heading">Java-разработчик</h4>
                        <div class="vacancy-new__salary">   </div>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/56/vakansii/778">
                        <h4 class="vacancy-new__heading">Java Developer</h4>
                        <div class="vacancy-new__salary"> до   160 000 <span>₽</span> </div>
                    </a>
                </div>
                """;

        List<Vacancy> result = DreamjobSource.parseHtml(html, BASE, "senior java");

        assertEquals(2, result.size());
        Vacancy empty = result.get(0);
        assertEquals("777", empty.externalId());
        assertEquals("Java-разработчик", empty.title());
        assertEquals("", empty.salary());
        assertEquals("", empty.company());
        assertEquals("", empty.city());
        assertNull(empty.publishedAt());
        assertEquals("https://dreamjob.ru/employers/55/vakansii/777", empty.url());
        assertEquals("senior java", empty.query());
        assertEquals("\u2014", empty.level());
        assertEquals("", empty.skills());
        assertEquals("до 160 000 ₽", result.get(1).salary());
        assertEquals("\u2014", result.get(1).level());
    }

    @Test
    void ignoresDetailPanelAndRequiresExactCardClasses() {
        String html = """
                <div class="vacancy-new__header">
                    <a class="vacancy-new__main-link" href="/employers/1/vakansii/999">
                        <h4 class="vacancy-new__heading">Detail Header</h4>
                    </a>
                </div>
                <div class="job-vacancy__block">
                    <div class="job-vacancy__head">
                        <a class="vacancy-new__main-link" href="/employers/1/vakansii/998">
                            <h4 class="vacancy-new__heading">Detail Block</h4>
                        </a>
                    </div>
                </div>
                <div class="vacancy-new"></div>
                <div class="vacancy-new__item"></div>
                <a class="vacancy-new__main-link" href="/employers/1/vakansii/997">
                    <h4 class="vacancy-new__heading">Outside Card</h4>
                </a>
                <div class="vacancy-new vacancy-new__item vacancy-new__item_selected">
                    <a class="vacancy-new__main-link" href="/employers/104286/vakansii/141058912">
                        <h4 class="vacancy-new__heading">Selected Card</h4>
                    </a>
                </div>
                """;

        List<Vacancy> result = DreamjobSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("141058912"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("Selected Card", result.get(0).title());
    }

    @Test
    void skipsBrokenCardsAndEnforcesHostWhitelist() {
        String html = """
                <div class="vacancy-new vacancy-new__item"><div>No anchor</div></div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="https://evil.example/employers/1/vakansii/1">
                        <h4 class="vacancy-new__heading">Foreign</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="https://dreamjob.ru.evil.example/employers/1/vakansii/2">
                        <h4 class="vacancy-new__heading">Suffix Trap</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="https://attacker@dreamjob.ru/employers/1/vakansii/3">
                        <h4 class="vacancy-new__heading">User Info</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/job-board/vacancy?vacancy_id=4">
                        <h4 class="vacancy-new__heading">Wrong Path</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/1/vakansii/abc">
                        <h4 class="vacancy-new__heading">Non Numeric Id</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/1/vakansii/5">
                        <h4 class="vacancy-new__heading">   </h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/10/vakansii/6/?utm=1">
                        <h4 class="vacancy-new__heading">Valid Relative</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="https://jobs.dreamjob.ru/employers/11/vakansii/7">
                        <h4 class="vacancy-new__heading">Allowed Subdomain</h4>
                    </a>
                </div>
                """;

        List<Vacancy> result = DreamjobSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("6", "7"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("https://dreamjob.ru/employers/10/vakansii/6", result.get(0).url());
        assertEquals("https://jobs.dreamjob.ru/employers/11/vakansii/7", result.get(1).url());
    }

    @Test
    void deduplicatesIdsInParseHtmlKeepingFirstCard() {
        String html = """
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/1/vakansii/888">
                        <h4 class="vacancy-new__heading">First</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/2/vakansii/888">
                        <h4 class="vacancy-new__heading">Duplicate</h4>
                    </a>
                </div>
                <div class="vacancy-new vacancy-new__item">
                    <a class="vacancy-new__main-link" href="/employers/3/vakansii/889">
                        <h4 class="vacancy-new__heading">Second</h4>
                    </a>
                </div>
                """;

        List<Vacancy> result = DreamjobSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("888", "889"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("First", result.get(0).title());
        assertEquals("Second", result.get(1).title());
    }

    @Test
    void returnsEmptyListWhenNoCardsPresent() {
        String html = """
                <html><body>
                    <div class="vacancy-new__header">
                        <a class="vacancy-new__main-link" href="/employers/1/vakansii/1">
                            <h4 class="vacancy-new__heading">Detail Only</h4>
                        </a>
                    </div>
                    <div class="vacancy-new"></div>
                </body></html>
                """;
        assertTrue(DreamjobSource.parseHtml(html, BASE, "java").isEmpty());
        assertTrue(DreamjobSource.parseHtml("", BASE, "java").isEmpty());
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
        DreamjobSource source = new DreamjobSource(transport, message -> { });

        List<Vacancy> result = source.search(site(5, null), "java", "UA/1.0");

        assertEquals(List.of("100", "200", "300"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(3, requests.size());
        assertEquals("https://dreamjob.ru/vakansii?jbfrp%5Btext%5D=java", requests.get(0).toString());
        assertEquals("https://dreamjob.ru/vakansii?jbfrp%5Btext%5D=java&page=2", requests.get(1).toString());
        assertEquals("https://dreamjob.ru/vakansii?jbfrp%5Btext%5D=java&page=3", requests.get(2).toString());
    }

    @Test
    void searchEncodesQueryHonorsMaxPagesAndUsesDefaultTimeoutAndBrowserHeaders() throws Exception {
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
        DreamjobSource source = new DreamjobSource(transport, message -> { });

        List<Vacancy> result = source.search(site(2, null), "java разработчик", "UA/1.0");

        assertEquals(List.of("101", "102"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertEquals("dreamjob.ru", requests.get(0).getHost());
        assertEquals("/vakansii", requests.get(0).getPath());
        assertEquals("jbfrp[text]=java разработчик", requests.get(0).getQuery());
        assertTrue(requests.get(0).getRawQuery().startsWith("jbfrp%5Btext%5D=java%20"), requests.get(0).toString());
        assertFalse(requests.get(0).getRawQuery().contains("page="), requests.get(0).toString());
        assertEquals("jbfrp[text]=java разработчик&page=2", requests.get(1).getQuery());
        assertEquals(List.of(Duration.ofSeconds(20), Duration.ofSeconds(20)), timeouts);
        assertTrue(userAgents.stream().allMatch(SourceSupport.BROWSER_USER_AGENT::equals));
        assertTrue(accepts.stream().allMatch("text/html"::equals));
    }

    @Test
    void firstPageEmptyLogsLayoutWarningAndStopsPagination() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        String html = """
                <html><body>
                    <div class="vacancy-new__header">No list cards, only detail panel</div>
                </body></html>
                """;
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, html);
        };
        DreamjobSource source = new DreamjobSource(transport, log::add);

        List<Vacancy> result = source.search(site(5, null), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("Dream Job") && line.contains("карточек не найдено")),
                log.toString());
    }

    @Test
    void emptyNextPageStopsPaginationWithoutWarning() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, page(uri) == 1
                    ? pageWithCards(901) : "<html><body></body></html>");
        };
        DreamjobSource source = new DreamjobSource(transport, log::add);

        List<Vacancy> result = source.search(site(4, null), "java", "UA/1.0");

        assertEquals(List.of("901"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void latePageHttpErrorReturnsCollectedVacanciesAndLogs() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (page(uri) == 1) return new SourceSupport.Response(200, pageWithCards(801));
            return new SourceSupport.Response(503, "");
        };
        DreamjobSource source = new DreamjobSource(transport, log::add);

        List<Vacancy> result = source.search(site(3, null), "java", "UA/1.0");

        assertEquals(List.of("801"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("возвращаем собранные вакансии")), log.toString());
        assertTrue(log.stream().anyMatch(line -> line.contains("Dream Job") && line.contains("страница 2")),
                log.toString());
    }

    @Test
    void firstPageErrorPropagates() {
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("dreamjob page 1 failed");
        };
        DreamjobSource source = new DreamjobSource(transport, log::add);

        IOException error = assertThrows(IOException.class,
                () -> source.search(site(2, null), "java", "UA/1.0"));

        assertNotNull(error.getMessage());
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void firstPageHttpErrorPropagatesHttpStatusException() {
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> new SourceSupport.Response(500, "");
        DreamjobSource source = new DreamjobSource(transport, log::add);

        SourceSupport.HttpStatusException error = assertThrows(SourceSupport.HttpStatusException.class,
                () -> source.search(site(2, null), "java", "UA/1.0"));

        assertEquals(500, error.statusCode());
        assertTrue(log.isEmpty(), log.toString());
    }

    private static AppConfig.Site site(int maxPages, Integer timeoutSeconds) {
        return new AppConfig.Site("dreamjob", true, "https://dreamjob.ru/", null, null, maxPages, null, null,
                timeoutSeconds);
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
                    <div class="vacancy-new vacancy-new__item">
                      <a class="vacancy-new__main-link" href="/employers/10/vakansii/%d">
                        <h4 class="vacancy-new__heading">Java %d</h4>
                      </a>
                    </div>
                    """.formatted(id, id));
        }
        html.append("</body></html>");
        return html.toString();
    }
}
