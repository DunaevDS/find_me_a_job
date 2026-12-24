package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GorodrabotSourceTest {
    private static final String BASE = "https://tumen.gorodrabot.ru/?q=java";

    @Test
    void parsesFullCard() {
        String html = """
                <html><body>
                <div class="vacancy snippet"
                     data-ym-vacancy="{&quot;vacancy_id&quot;:1200528827,&quot;source_name&quot;:&quot;hirify.me&quot;}">
                  <div class="snippet__inner">
                    <div class="snippet__body">
                      <h2 class="snippet__title">
                        <a class="snippet__title-link link"
                           href="https://gorodrabot.ru/advert/1200528827/java_razrabotchik_java_developer_stajer_tumen">Java разработчик/Java Developer (стажер)</a>
                      </h2>
                      <div class="snippet__salary-group">
                        <span class="snippet__salary">
                          <span class="snippet__salary-pref">от</span>
                          52 000 <span class="snippet__currency"> ₽</span>
                        </span>
                      </div>
                      <ul class="snippet__meta-list">
                        <li class="snippet__meta-item snippet__meta-item_company">
                          <span class="snippet__meta-value">Aston</span>
                        </li>
                        <li class="snippet__meta-item snippet__meta-item_location">
                          <span class="snippet__meta-value">Тюмень</span>
                        </li>
                      </ul>
                      <div class="snippet__desc">Ищем Java-разработчика, Spring, Git</div>
                    </div>
                  </div>
                </div>
                </body></html>
                """;

        List<Vacancy> result = GorodrabotSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("gorodrabot", vacancy.source());
        assertEquals("1200528827", vacancy.externalId());
        assertEquals("Java разработчик/Java Developer (стажер)", vacancy.title());
        assertEquals("Aston", vacancy.company());
        assertEquals("от 52 000 ₽", vacancy.salary());
        assertEquals("Тюмень", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://gorodrabot.ru/advert/1200528827/java_razrabotchik_java_developer_stajer_tumen",
                vacancy.url());
        assertEquals("java", vacancy.query());
        assertEquals("junior", vacancy.level());
        assertEquals("Ищем Java-разработчика, Spring, Git", vacancy.skills());
    }

    @Test
    void gluesTwoSalarySpansAndDetectsLevelFromDescriptionNotQuery() {
        String html = """
                <div class="vacancy snippet">
                  <h2 class="snippet__title">
                    <a class="snippet__title-link" href="https://gorodrabot.ru/advert/501/java_developer">Java Developer</a>
                  </h2>
                  <div class="snippet__salary-group">
                    <span class="snippet__salary">от 70 000 ₽</span>
                    <span class="snippet__salary">до 100 000 ₽</span>
                  </div>
                  <div class="snippet__meta-item snippet__meta-item_company">Acme</div>
                  <div class="snippet__meta-item snippet__meta-item_location">Тюмень</div>
                  <div class="snippet__desc">Senior Java, Spring Boot</div>
                </div>
                """;

        List<Vacancy> result = GorodrabotSource.parseHtml(html, BASE, "junior java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertTrue(vacancy.salary().contains("от 70 000") && vacancy.salary().contains("100 000"),
                "зарплата должна склеивать оба диапазона: " + vacancy.salary());
        assertEquals("senior", vacancy.level());
        assertEquals("junior java", vacancy.query());
        assertEquals("Senior Java, Spring Boot", vacancy.skills());
    }

    @Test
    void parsesPublishedDateWhenPresentAndLeavesNullWhenAbsent() {
        String html = """
                <div class="vacancy snippet">
                  <h2 class="snippet__title">
                    <a class="snippet__title-link" href="https://gorodrabot.ru/advert/601/java">Java 601</a>
                  </h2>
                  <time datetime="2026-12-17T16:27:11+03:00">3 часа назад</time>
                </div>
                <div class="vacancy snippet">
                  <h2 class="snippet__title">
                    <a class="snippet__title-link" href="https://gorodrabot.ru/advert/602/java">Java 602</a>
                  </h2>
                </div>
                """;

        List<Vacancy> result = GorodrabotSource.parseHtml(html, BASE, "java");

        assertEquals(Instant.parse("2026-12-17T13:27:11Z"), result.get(0).publishedAt());
        assertNull(result.get(1).publishedAt());
    }

    @Test
    void validatesHostsAndSkipsBrokenCardsAndDeduplicates() {
        String html = """
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://gorodrabot.ru/advert/101/java">Base host</a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://tumen.gorodrabot.ru/advert/102/java">Subdomain</a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="/advert/103/java">Relative</a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://evil.example/advert/201/java">Foreign</a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://gorodrabot.ru.evil.example/advert/202/java">Suffix trap</a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://gorodrabot.ru/vacancy/203">Wrong path</a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://gorodrabot.ru/advert/204/java">   </a>
                </div>
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://gorodrabot.ru/advert/101/java_dup">Duplicate</a>
                </div>
                """;

        List<Vacancy> result = GorodrabotSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("101", "102", "103"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("Base host", result.get(0).title());
        assertEquals("https://tumen.gorodrabot.ru/advert/102/java", result.get(1).url());
        assertEquals("https://tumen.gorodrabot.ru/advert/103/java", result.get(2).url());
    }

    @Test
    void returnsEmptyForEmptyHtml() {
        assertTrue(GorodrabotSource.parseHtml("", BASE, "java").isEmpty());
        assertTrue(GorodrabotSource.parseHtml("<html><body></body></html>", BASE, "java").isEmpty());
    }

    @Test
    void secondPageUsesP2QueryParameter() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (requests.size() == 1) return new SourceSupport.Response(200, card(701));
            return new SourceSupport.Response(200, card(702));
        };
        GorodrabotSource source = new GorodrabotSource(transport, message -> { });

        List<Vacancy> result = source.search(site("https://tumen.gorodrabot.ru/", 2), "java разработчик", "UA/1.0");

        assertEquals(List.of("701", "702"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.get(0).getQuery().contains("q=java"), requests.get(0).toString());
        assertFalse(requests.get(0).getQuery().contains("p=2"), requests.get(0).toString());
        assertTrue(requests.get(1).getQuery().contains("p=2"), requests.get(1).toString());
    }

    @Test
    void latePageErrorReturnsAlreadyCollectedVacanciesAndLogs() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (requests.size() == 1) return new SourceSupport.Response(200, card(801));
            throw new IOException("gorodrabot page 2 failed");
        };
        GorodrabotSource source = new GorodrabotSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tumen.gorodrabot.ru/", 3), "java", "UA/1.0");

        assertEquals(List.of("801"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(uri -> "tumen.gorodrabot.ru".equals(uri.getHost())));
        assertTrue(log.stream().anyMatch(line -> line.contains("возвращаем собранные вакансии")), log.toString());
    }

    @Test
    void firstPageErrorPropagates() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("gorodrabot page 1 failed");
        };
        GorodrabotSource source = new GorodrabotSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site("https://tumen.gorodrabot.ru/", 2), "java", "UA/1.0"));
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
        GorodrabotSource source = new GorodrabotSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tumen.gorodrabot.ru/", 5), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("карточек не найдено")), log.toString());
    }

    @Test
    void repeatedPageStopsAndBrokenCardIsLogged() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        String html = """
                <div class="vacancy snippet">
                  <a class="snippet__title-link" href="https://evil.example/advert/999/java">Broken</a>
                </div>
                %s
                """.formatted(card(901));
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, html);
        };
        GorodrabotSource source = new GorodrabotSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tumen.gorodrabot.ru/", 5), "java", "UA/1.0");

        assertEquals(List.of("901"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size(), "повторная страница должна остановить пагинацию");
        assertTrue(log.stream().anyMatch(line -> line.contains("пропущены карточки")), log.toString());
    }

    private static AppConfig.Site site(String url, int maxPages) {
        return new AppConfig.Site("gorodrabot", true, url, null, null, maxPages, null, null, null);
    }

    private static String card(int id) {
        return """
                <div class="vacancy snippet">
                  <h2 class="snippet__title">
                    <a class="snippet__title-link" href="https://gorodrabot.ru/advert/%d/java">Java %d</a>
                  </h2>
                </div>
                """.formatted(id, id);
    }
}
