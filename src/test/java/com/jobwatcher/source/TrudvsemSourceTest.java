package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrudvsemSourceTest {
    private static final String REGION = "7200000000000";
    private static final String VACANCY_ID = "5a85bb08-f1df-11f0-ba7d-9959eb3311ba";
    private static final String VACANCY_URL = "https://trudvsem.ru/vacancy/card/1137608000881/" + VACANCY_ID;
    private static final String BASE = "https://trudvsem.ru/";

    @Test
    void parsesMatchingRegionAndMapsAllFields() throws Exception {
        String json = """
                {
                  "status": "200",
                  "request": {"api": "v1"},
                  "meta": {"total": 1, "limit": 100},
                  "results": {"vacancies": [
                    {"vacancy": {
                      "id": "%s",
                      "job-name": "  Java-разработчик  ",
                      "company": {"name": "ООО Ромашка"},
                      "region": {"region_code": "%s", "name": "Тюменская область"},
                      "creation-date": "2026-01-15",
                      "salary": "от 55000",
                      "salary_min": 55000,
                      "salary_max": 110000,
                      "vac_url": "%s",
                      "addresses": {"address": [
                        {"location": "Тюменская область, г. Тюмень, ул. Ленина, 1"}
                      ]},
                      "requirements": "Опыт работы Senior",
                      "duty": "Разработка сервисов",
                      "skills": ["Java", "Spring"]
                    }}
                  ]}
                }
                """.formatted(VACANCY_ID, REGION, VACANCY_URL);

        List<Vacancy> result = TrudvsemSource.parseJson(json, REGION, "java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("trudvsem", vacancy.source());
        assertEquals(VACANCY_ID, vacancy.externalId());
        assertEquals("Java-разработчик", vacancy.title());
        assertEquals("ООО Ромашка", vacancy.company());
        assertTrue(vacancy.salary().contains("55000") && vacancy.salary().contains("110000")
                && vacancy.salary().contains("₽"), vacancy.salary());
        assertEquals("Тюменская область, г. Тюмень, ул. Ленина, 1", vacancy.city());
        assertEquals(Instant.parse("2026-01-14T21:00:00Z"), vacancy.publishedAt());
        assertEquals(VACANCY_URL, vacancy.url());
        assertEquals("java", vacancy.query());
        assertEquals("senior", vacancy.level());
        assertEquals("Java, Spring", vacancy.skills());
    }

    @Test
    void filtersByRegionClientSideAndTrimsConfiguredRegion() throws Exception {
        String json = response(2,
                vacancyJson("1", "7700000000000", "Java Москва", "1137608000881", ""),
                vacancyJson("2", REGION, "Java Тюмень", "1137608000881", ""));

        assertEquals(List.of("2"), TrudvsemSource.parseJson(json, REGION, "java")
                .stream().map(Vacancy::externalId).toList());
        assertEquals(List.of("2"), TrudvsemSource.parseJson(json, "  " + REGION + " ", "java")
                .stream().map(Vacancy::externalId).toList());
        assertEquals(List.of("1"), TrudvsemSource.parseJson(json, "7700000000000", "java")
                .stream().map(Vacancy::externalId).toList());
    }

    @Test
    void emptyOrBlankRegionReturnsVacanciesFromAllRegions() throws Exception {
        String json = response(2,
                vacancyJson("1", "7700000000000", "Java Москва", "1137608000881", ""),
                vacancyJson("2", REGION, "Java Тюмень", "1137608000881", ""));

        assertEquals(List.of("1", "2"), TrudvsemSource.parseJson(json, null, "java")
                .stream().map(Vacancy::externalId).toList());
        assertEquals(List.of("1", "2"), TrudvsemSource.parseJson(json, "", "java")
                .stream().map(Vacancy::externalId).toList());
        assertEquals(List.of("1", "2"), TrudvsemSource.parseJson(json, "   ", "java")
                .stream().map(Vacancy::externalId).toList());
    }

    @Test
    void returnsEmptyListForEmptyOrRegionFilteredOutResults() throws Exception {
        assertTrue(TrudvsemSource.parseJson(response(0), REGION, "java").isEmpty());

        String otherRegion = response(1, vacancyJson("1", "7700000000000", "Java Москва", "1137608000881", ""));
        assertTrue(TrudvsemSource.parseJson(otherRegion, REGION, "java").isEmpty());
    }

    @Test
    void usesSalaryMinMaxFallbacksAndRegionNameAsCityAndDoesNotDeriveLevelFromQuery() throws Exception {
        String json = response(4,
                vacancyJson("1", REGION, "Java Developer", "1137608000881",
                        ",\"salary\":\"от 31157\",\"creation-date\":\"not-a-date\""),
                vacancyJson("2", REGION, "Java Developer", "1137608000881",
                        ",\"salary_min\":55000"),
                vacancyJson("3", REGION, "Java Developer", "1137608000881",
                        ",\"salary_min\":0,\"salary_max\":110000"),
                vacancyJson("4", REGION, "Java Developer", "1137608000881",
                        ",\"salary_min\":0,\"salary_max\":0,\"salary\":\"от 40000 «руб.»\""));

        List<Vacancy> result = TrudvsemSource.parseJson(json, REGION, "senior java");

        assertEquals(4, result.size());
        assertEquals("от 31157 ₽", result.get(0).salary());
        assertEquals("Тюменская область", result.get(0).city(), "без address город берётся из region.name");
        assertNull(result.get(0).publishedAt(), "некорректная дата должна давать null");
        assertEquals("\u2014", result.get(0).level(), "уровень не берётся из поискового запроса");
        assertEquals("senior java", result.get(0).query());

        assertEquals("от 55000 ₽", result.get(1).salary());
        assertEquals("до 110000 ₽", result.get(2).salary());
        assertEquals("от 40000 ₽", result.get(3).salary());
    }

    @Test
    void skipsMalformedCardsWithInvalidUrlOrIdMismatchAndDeduplicates() throws Exception {
        String wrongId = "{\"vacancy\":{\"id\":\"999\",\"job-name\":\"Wrong id\","
                + "\"region\":{\"region_code\":\"" + REGION + "\"},"
                + "\"vac_url\":\"https://trudvsem.ru/vacancy/card/1137608000881/actual-id\"}}";
        String foreignHost = "{\"vacancy\":{\"id\":\"3\",\"job-name\":\"Foreign\","
                + "\"region\":{\"region_code\":\"" + REGION + "\"},"
                + "\"vac_url\":\"https://evil.example/vacancy/card/1137608000881/3\"}}";
        String noRegion = "{\"vacancy\":{\"id\":\"4\",\"job-name\":\"No region\","
                + "\"vac_url\":\"https://trudvsem.ru/vacancy/card/1137608000881/4\"}}";
        String noTitle = "{\"vacancy\":{\"id\":\"5\",\"region\":{\"region_code\":\"" + REGION + "\"},"
                + "\"vac_url\":\"https://trudvsem.ru/vacancy/card/1137608000881/5\"}}";
        String json = response(6,
                wrongId,
                foreignHost,
                noRegion,
                noTitle,
                vacancyJson("6", REGION, "Valid Java", "1137608000881", ""),
                vacancyJson("6", REGION, "Valid Java duplicate", "1137608000881", ""));

        List<Vacancy> result = TrudvsemSource.parseJson(json, REGION, "java");

        assertEquals(List.of("6"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("Valid Java", result.get(0).title());
    }

    @Test
    void rejectsInvalidJsonApiStatusAndOnlyBrokenCards() throws Exception {
        assertThrows(IOException.class, () -> TrudvsemSource.parseJson("{", REGION, "java"));
        assertThrows(IOException.class, () -> TrudvsemSource.parseJson("[]", REGION, "java"));
        assertThrows(IOException.class, () -> TrudvsemSource.parseJson(
                "{\"status\":\"500\",\"results\":{\"vacancies\":[]}}", REGION, "java"));
        assertThrows(IOException.class, () -> TrudvsemSource.parseJson(
                "{\"status\":\"200\",\"meta\":{\"total\":1},\"results\":{}}", REGION, "java"));

        String onlyBroken = response(1,
                "{\"vacancy\":{\"id\":\"5\",\"region\":{\"region_code\":\"" + REGION + "\"}}}");
        IOException error = assertThrows(IOException.class,
                () -> TrudvsemSource.parseJson(onlyBroken, REGION, "java"));
        assertNotNull(error.getMessage());
    }

    @Test
    void acceptsMissingVacanciesArrayWhenApiExplicitlyReportsZeroResults() throws IOException {
        assertTrue(TrudvsemSource.parseJson("{\"status\":\"200\",\"meta\":{\"total\":0},\"results\":{}}",
                REGION, "java").isEmpty());
    }

    @Test
    void searchUsesConfiguredTimeoutUserAgentAndApiQueryParameters() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> userAgents = new ArrayList<>();
        List<String> accepts = new ArrayList<>();
        List<Duration> timeouts = new ArrayList<>();
        SourceSupport.Transport transport = new SourceSupport.Transport() {
            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept) {
                throw new AssertionError("3-arg не должен вызываться");
            }

            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept, Duration timeout) {
                requests.add(uri);
                userAgents.add(userAgent);
                accepts.add(accept);
                timeouts.add(timeout);
                return new SourceSupport.Response(200,
                        response(1, vacancyJson("1", REGION, "Java Developer", "1137608000881", "")));
            }
        };
        TrudvsemSource source = new TrudvsemSource(transport, message -> { });

        List<Vacancy> result = source.search(site(REGION, 1, 90), "java", "UA/1.0");

        assertEquals(List.of("1"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(1, requests.size());
        URI uri = requests.get(0);
        assertEquals("opendata.trudvsem.ru", uri.getHost());
        assertEquals("/api/v1/vacancies", uri.getPath());
        assertTrue(uri.getQuery().contains("text=java"), uri.toString());
        assertTrue(uri.getQuery().contains("limit=100"), uri.toString());
        assertTrue(uri.getQuery().contains("offset=0"), uri.toString());
        assertEquals(List.of("UA/1.0"), userAgents);
        assertEquals(List.of("application/json"), accepts);
        assertEquals(List.of(Duration.ofSeconds(90)), timeouts);
    }

    @Test
    void searchUsesDefaultTwentySecondTimeoutWhenSiteTimeoutAbsent() throws Exception {
        List<Duration> timeouts = new ArrayList<>();
        SourceSupport.Transport transport = new SourceSupport.Transport() {
            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept) {
                throw new AssertionError("3-arg не должен вызываться");
            }

            @Override
            public SourceSupport.Response get(URI uri, String userAgent, String accept, Duration timeout) {
                timeouts.add(timeout);
                return new SourceSupport.Response(200, response(0));
            }
        };
        TrudvsemSource source = new TrudvsemSource(transport, message -> { });

        List<Vacancy> result = source.search(site(REGION, 5, null), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(List.of(Duration.ofSeconds(20)), timeouts);
    }

    @Test
    void searchStopsWhenTotalReachedAndLogsSkippedBrokenCard() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        String broken = "{\"vacancy\":{\"id\":\"5\",\"region\":{\"region_code\":\"" + REGION + "\"}}}";
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, response(2, broken,
                    vacancyJson("1", REGION, "Java Developer", "1137608000881", "")));
        };
        TrudvsemSource source = new TrudvsemSource(transport, log::add);

        List<Vacancy> result = source.search(site(REGION, 5, null), "java", "UA/1.0");

        assertEquals(List.of("1"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(1, requests.size(), "при достижении meta.total пагинация должна остановиться");
        assertTrue(log.stream().anyMatch(line -> line.contains("пропущена некорректная вакансия")), log.toString());
    }

    @Test
    void latePageErrorReturnsAlreadyCollectedVacanciesAndLogs() throws Exception {
        List<URI> requests = new ArrayList<>();
        List<String> log = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (requests.size() == 1) {
                return new SourceSupport.Response(200,
                        response(250, vacancyJson("1", REGION, "Java Developer", "1137608000881", "")));
            }
            throw new IOException("trudvsem page 2 failed");
        };
        TrudvsemSource source = new TrudvsemSource(transport, log::add);

        List<Vacancy> result = source.search(site(REGION, 3, null), "java", "UA/1.0");

        assertEquals(List.of("1"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(uri -> "opendata.trudvsem.ru".equals(uri.getHost())));
        assertTrue(log.stream().anyMatch(line -> line.contains("возвращаем собранные вакансии")), log.toString());
    }

    @Test
    void firstPageErrorPropagates() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("trudvsem page 1 failed");
        };
        TrudvsemSource source = new TrudvsemSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site(REGION, 2, null), "java", "UA/1.0"));
        assertNotNull(error.getMessage());
    }

    @Test
    void firstPageHttpErrorPropagatesStatusException() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> new SourceSupport.Response(500, "");
        TrudvsemSource source = new TrudvsemSource(transport, message -> { });

        SourceSupport.HttpStatusException error = assertThrows(SourceSupport.HttpStatusException.class,
                () -> source.search(site(REGION, 2, null), "java", "UA/1.0"));
        assertEquals(500, error.statusCode());
    }

    @Test
    void searchWithoutRegionSearchesGlobally() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200,
                    response(2,
                            vacancyJson("1", "7700000000000", "Java Москва", "1137608000881", ""),
                            vacancyJson("2", REGION, "Java Тюмень", "1137608000881", "")));
        };
        TrudvsemSource source = new TrudvsemSource(transport, message -> { });

        List<Vacancy> withoutRegion = source.search(site(null, 1, null), "java", "UA/1.0");
        List<Vacancy> blankRegion = source.search(site("   ", 1, null), "java", "UA/1.0");

        assertEquals(List.of("1", "2"), withoutRegion.stream().map(Vacancy::externalId).toList());
        assertEquals(List.of("1", "2"), blankRegion.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(uri -> uri.getQuery().contains("text=java")),
                requests.toString());
    }

    @Test
    void malformedJsonFromSearchPropagatesWhenNothingCollected() {
        SourceSupport.Transport transport = (uri, userAgent, accept) ->
                new SourceSupport.Response(200, "{not json");
        TrudvsemSource source = new TrudvsemSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site(REGION, 2, null), "java", "UA/1.0"));
        assertFalse(error.getMessage().isBlank());
    }

    private static AppConfig.Site site(String region, int maxPages, Integer timeoutSeconds) {
        return new AppConfig.Site("trudvsem", true, BASE, null, null, maxPages, region, null, timeoutSeconds);
    }

    private static String response(int total, String... vacancies) {
        return "{\"status\":\"200\",\"meta\":{\"total\":" + total + ",\"limit\":100},"
                + "\"results\":{\"vacancies\":[" + String.join(",", vacancies) + "]}}";
    }

    private static String vacancyJson(String id, String regionCode, String jobName, String companyCode, String extra) {
        String url = "https://trudvsem.ru/vacancy/card/" + companyCode + "/" + id;
        return "{\"vacancy\":{\"id\":\"" + id + "\",\"job-name\":\"" + jobName + "\","
                + "\"company\":{\"name\":\"Acme\"},"
                + "\"region\":{\"region_code\":\"" + regionCode + "\",\"name\":\"Тюменская область\"},"
                + "\"vac_url\":\"" + url + "\"" + extra + "}}";
    }
}
