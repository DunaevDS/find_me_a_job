package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuperjobSourceTest {
    private static final String BASE = "https://tyumen.superjob.ru/vacancy/search/?keywords=java";

    @Test
    void parsesFullCard() {
        String html = """
                <html><body>
                <div class="UPZw6 f-test-vacancy-item-52330554 Xn+RT">
                  <div class="OoIVT">
                    <a class="kk3vp f-test-link-Java_razrabotchik"
                       href="https://tyumen.superjob.ru/vakansii/stazhjor-razrabotchik-java-52330554.html">
                      Java-разработчик
                    </a>
                  </div>
                  <div class="f-test-text-company-item-salary">от 150 000 ₽ /месяц, на руки</div>
                  <span class="f-test-text-vacancy-item-company-name"><a href="/clients/1">Acme</a></span>
                  <span class="_3aLuv UpZks LNdVQ _1JyvO">Тюмень</span>
                </div>
                </body></html>
                """;

        List<Vacancy> result = SuperjobSource.parseHtml(html, BASE, "java", "Тюмень");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("superjob", vacancy.source());
        assertEquals("52330554", vacancy.externalId());
        assertEquals("Java-разработчик", vacancy.title());
        assertEquals("Acme", vacancy.company());
        assertEquals("от 150 000 ₽ /месяц, на руки", vacancy.salary());
        assertEquals("Тюмень", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://tyumen.superjob.ru/vakansii/stazhjor-razrabotchik-java-52330554.html", vacancy.url());
        assertEquals("java", vacancy.query());
        assertEquals("\u2014", vacancy.level());
    }

    @Test
    void filtersByCityInCardLocationOrRegionalHost() {
        String html = """
                <html><body>
                %s
                %s
                %s
                %s
                </body></html>
                """.formatted(
                card("101", "https://tambov.superjob.ru/vakansii/programmist-asutp-101.html",
                        "Программист АСУТП", "от 100 000 ₽", null),
                card("202", "https://www.superjob.ru/vakansii/java-dev-202.html",
                        "Java Developer", "По договорённости", "Тюмень"),
                card("203", "/vakansii/java-dev-203.html",
                        "Java Backend", "120 000 ₽", null),
                card("104", "https://spb.superjob.ru/vakansii/java-dev-104.html",
                        "Java Developer SPb", "140 000 ₽", "Москва"));

        List<Vacancy> result = SuperjobSource.parseHtml(html, BASE, "java", "Тюмень");

        assertEquals(List.of("202", "203"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("Тюмень", result.get(0).city());
        assertEquals("Тюмень", result.get(1).city(), "город из конфига подставляется для карточки регионального поддомена");
        assertEquals("https://www.superjob.ru/vakansii/java-dev-202.html", result.get(0).url());
        assertEquals("https://tyumen.superjob.ru/vakansii/java-dev-203.html", result.get(1).url());
    }

    @Test
    void doesNotFilterByCityWhenConfigCityBlank() {
        String html = card("101", "https://tambov.superjob.ru/vakansii/programmist-asutp-101.html",
                "Программист АСУТП", "от 100 000 ₽", null);

        assertEquals(List.of("101"),
                SuperjobSource.parseHtml(html, BASE, "java", null).stream().map(Vacancy::externalId).toList());
        assertEquals(List.of("101"),
                SuperjobSource.parseHtml(html, BASE, "java", "  ").stream().map(Vacancy::externalId).toList());
    }

    @Test
    void detectsLevelFromCardDataButNotFromQuery() {
        String html = """
                %s
                %s
                """.formatted(
                card("301", "https://tyumen.superjob.ru/vakansii/middle-java-dev-301.html",
                        "Middle Java Developer", "150 000 ₽", "Тюмень"),
                card("302", "https://tyumen.superjob.ru/vakansii/java-dev-302.html",
                        "Java Developer", "150 000 ₽", "Тюмень"));

        List<Vacancy> result = SuperjobSource.parseHtml(html, BASE, "senior java", "Тюмень");

        assertEquals("middle", result.get(0).level());
        assertEquals("\u2014", result.get(1).level());
        assertEquals("senior java", result.get(1).query());
    }

    @Test
    void skipsMalformedForeignAndIdMismatchCardsAndDeduplicates() {
        String html = """
                <html><body>
                <div class="f-test-vacancy-item-900"></div>
                <div class="f-test-vacancy-item-901">
                  <a class="f-test-link-Bad" href="https://evil.example/vakansii/java-dev-901.html">Foreign</a>
                </div>
                <div class="f-test-vacancy-item-902">
                  <a class="f-test-link-Bad" href="https://tyumen.superjob.ru/vakansii/java-dev-999.html">Mismatch</a>
                </div>
                %s
                %s
                </body></html>
                """.formatted(
                card("903", "https://tyumen.superjob.ru/vakansii/java-dev-903.html", "Java 903", "1 ₽", "Тюмень"),
                card("903", "https://tyumen.superjob.ru/vakansii/java-dev-903.html", "Java 903 duplicate", "1 ₽", "Тюмень"));

        List<Vacancy> result = SuperjobSource.parseHtml(html, BASE, "java", "Тюмень");

        assertEquals(List.of("903"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("Java 903", result.get(0).title());
    }

    @Test
    void returnsEmptyForEmptyHtml() {
        assertTrue(SuperjobSource.parseHtml("", BASE, "java", "Тюмень").isEmpty());
        assertTrue(SuperjobSource.parseHtml("<html><body></body></html>", BASE, "java", "Тюмень").isEmpty());
    }

    @Test
    void latePageErrorReturnsAlreadyCollectedVacanciesAndLogs() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (requests.size() == 1) return new SourceSupport.Response(200, card("801",
                    "https://tyumen.superjob.ru/vakansii/java-dev-801.html", "Java 801", "100 000 ₽", "Тюмень"));
            throw new IOException("superjob page 2 failed");
        };
        SuperjobSource source = new SuperjobSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tyumen.superjob.ru/", "Тюмень", 3), "java", "UA/1.0");

        assertEquals(List.of("801"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(uri -> "tyumen.superjob.ru".equals(uri.getHost())));
        assertTrue(log.stream().anyMatch(line -> line.contains("возвращаем собранные вакансии")), log.toString());
    }

    @Test
    void firstPageErrorPropagates() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("superjob page 1 failed");
        };
        SuperjobSource source = new SuperjobSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site("https://tyumen.superjob.ru/", "Тюмень", 2), "java", "UA/1.0"));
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
        SuperjobSource source = new SuperjobSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tyumen.superjob.ru/", "Тюмень", 5), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertTrue(log.stream().anyMatch(line -> line.contains("карточек не найдено")), log.toString());
    }

    @Test
    void repeatedPageStopsAndBrokenCardIsLogged() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        String html = """
                <div class="f-test-vacancy-item-899">
                  <a class="f-test-link-Broken" href="https://tyumen.superjob.ru/vakansii/java-dev-000.html">Broken</a>
                </div>
                %s
                """.formatted(card("901", "https://tyumen.superjob.ru/vakansii/java-dev-901.html",
                "Java 901", "100 000 ₽", "Тюмень"));
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, html);
        };
        SuperjobSource source = new SuperjobSource(transport, log::add);

        List<Vacancy> result = source.search(site("https://tyumen.superjob.ru/", "Тюмень", 5), "java", "UA/1.0");

        assertEquals(List.of("901"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size(), "повторная страница должна остановить пагинацию");
        assertTrue(log.stream().anyMatch(line -> line.contains("пропущены карточки")), log.toString());
    }

    private static AppConfig.Site site(String url, String city, int maxPages) {
        return new AppConfig.Site("superjob", true, url, null, null, maxPages, null, city, null);
    }

    private static String card(String id, String href, String title, String salary, String city) {
        String address = city == null ? ""
                : "<span class=\"_3aLuv UpZks LNdVQ _1JyvO\">" + city + "</span>";
        return """
                <div class="UPZw6 f-test-vacancy-item-%s Xn+RT">
                  <div class="OoIVT">
                    <a class="kk3vp f-test-link-Title" href="%s">%s</a>
                  </div>
                  <div class="f-test-text-company-item-salary">%s</div>
                  <span class="f-test-text-vacancy-item-company-name">Acme</span>
                  %s
                </div>
                """.formatted(id, href, title, salary, address);
    }
}
