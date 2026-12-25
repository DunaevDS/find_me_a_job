package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceSearchTest {
    private static final String HH_AREA_URL = "https://tyumen.hh.ru/";
    private static final String HABR_URL = "https://career.habr.com";

    @Test
    void hhEmptyApiResultReturnsEmptyWithoutHtmlFallback() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, "{\"items\":[],\"page\":0,\"pages\":0}");
        };
        HhSource source = new HhSource(transport, message -> { });

        List<Vacancy> result = source.search(site("hh", HH_AREA_URL, null, 95, 2), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertEquals("api.hh.ru", requests.get(0).getHost());
    }

    @Test
    void hhBlankApiBodyFallsBackToHtml() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if ("api.hh.ru".equals(uri.getHost())) return new SourceSupport.Response(200, "");
            return new SourceSupport.Response(200, hhHtmlCard(501));
        };
        HhSource source = new HhSource(transport, message -> { });

        List<Vacancy> result = source.search(site("hh", HH_AREA_URL, null, 95, 1), "java", "UA/1.0");

        assertEquals(List.of("501"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertEquals("api.hh.ru", requests.get(0).getHost());
        assertEquals("tyumen.hh.ru", requests.get(1).getHost());
    }

    @Test
    void hhLateApiErrorReturnsAlreadyCollectedVacanciesWithoutHtmlFallback() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            String query = uri.getQuery();
            if (query.contains("page=0")) {
                return new SourceSupport.Response(200, hhApiPage(0, 3, "{\"id\":\"1\",\"name\":\"Java Developer\"}"));
            }
            throw new IOException("page 1 failed");
        };
        HhSource source = new HhSource(transport, message -> { });

        List<Vacancy> result = source.search(site("hh", HH_AREA_URL, null, 95, 3), "java", "UA/1.0");

        assertEquals(List.of("1"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(uri -> "api.hh.ru".equals(uri.getHost())));
    }

    @Test
    void hhApi403StartsCooldownThenRetriesAfterTenMinutes() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
        List<URI> apiRequests = new ArrayList<>();
        List<URI> htmlRequests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            if ("api.hh.ru".equals(uri.getHost())) {
                apiRequests.add(uri);
                if (apiRequests.size() == 1) return new SourceSupport.Response(403, "");
                return new SourceSupport.Response(200,
                        hhApiPage(0, 1, "{\"id\":\"602\",\"name\":\"Java 602\"}"));
            }
            htmlRequests.add(uri);
            return new SourceSupport.Response(200, hhHtmlCard(601));
        };
        HhSource source = new HhSource(transport, message -> { }, clock);
        AppConfig.Site site = site("hh", HH_AREA_URL, null, 95, 1);

        List<Vacancy> first = source.search(site, "java", "UA/1.0");
        assertEquals(List.of("601"), first.stream().map(Vacancy::externalId).toList());
        assertEquals(1, apiRequests.size());
        assertEquals(1, htmlRequests.size());

        List<Vacancy> second = source.search(site, "java", "UA/1.0");
        assertEquals(List.of("601"), second.stream().map(Vacancy::externalId).toList());
        assertEquals(1, apiRequests.size(), "во время cooldown HH API не запрашивается");
        assertEquals(2, htmlRequests.size());

        clock.advance(Duration.ofMinutes(11));
        List<Vacancy> third = source.search(site, "java", "UA/1.0");
        assertEquals(List.of("602"), third.stream().map(Vacancy::externalId).toList());
        assertEquals(2, apiRequests.size(), "после cooldown HH API запрашивается снова");
        assertEquals(2, htmlRequests.size());
    }

    @Test
    void hhDoesNotCache400Or429() throws Exception {
        List<Integer> statuses = new ArrayList<>(List.of(400, 429));
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            if (!"api.hh.ru".equals(uri.getHost())) return new SourceSupport.Response(200, hhHtmlCard(601));
            if (!statuses.isEmpty()) return new SourceSupport.Response(statuses.removeFirst(), "");
            return new SourceSupport.Response(200, hhApiPage(0, 1, "{\"id\":\"602\",\"name\":\"Java 602\"}"));
        };
        var source = new HhSource(transport, message -> { });
        var site = site("hh", HH_AREA_URL, null, 95, 1);

        assertEquals("601", source.search(site, "java", "UA/1.0").getFirst().externalId());
        assertEquals("601", source.search(site, "jvm", "UA/1.0").getFirst().externalId());
        assertEquals("602", source.search(site, "джава", "UA/1.0").getFirst().externalId());
    }

    @Test
    void hhSkipsBrokenApiCardAndKeepsResultsOnRepeatedPage() throws Exception {
        var log = new ArrayList<String>();
        String valid = "{\"id\":\"602\",\"name\":\"Java 602\"}";
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            assertEquals("api.hh.ru", uri.getHost());
            return new SourceSupport.Response(200, uri.getQuery().contains("page=0")
                    ? hhApiPage(0, 2, "null," + valid) : hhApiPage(1, 2, valid));
        };
        var source = new HhSource(transport, log::add);

        assertEquals(List.of("602"), source.search(site("hh", HH_AREA_URL, null, 95, 2), "java", "UA/1.0")
                .stream().map(Vacancy::externalId).toList());
        assertTrue(log.stream().anyMatch(line -> line.contains("некорректная вакансия")));
        assertTrue(log.stream().anyMatch(line -> line.contains("повторяет")));
    }

    @Test
    void hhResolvesNestedRegionAndSendsAreaId() throws Exception {
        List<URI> requests = new ArrayList<>();
        String areas = """
                [
                  {"id":"1","name":"Москва","areas":[]},
                  {"id":"2","name":"Регионы","areas":[
                    {"id":"95","name":"Тюмень","areas":[]}
                  ]}
                ]
                """;
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if (uri.getPath().equals("/areas")) return new SourceSupport.Response(200, areas);
            return new SourceSupport.Response(200, "{\"items\":[],\"page\":0,\"pages\":0}");
        };
        HhSource source = new HhSource(transport, message -> { });

        List<Vacancy> result = source.search(site("hh", HH_AREA_URL, " Тюмень ", null, 1), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(2, requests.size());
        assertEquals("/areas", requests.get(0).getPath());
        assertEquals("api.hh.ru", requests.get(1).getHost());
        assertTrue(requests.get(1).getQuery().contains("area=95"), requests.get(1).toString());
    }

    @Test
    void hhUnknownRegionFailsWithoutVacancySearchRequest() {
        List<URI> requests = new ArrayList<>();
        String areas = "[{\"id\":\"95\",\"name\":\"Тюмень\",\"areas\":[]}]";
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, areas);
        };
        HhSource source = new HhSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site("hh", HH_AREA_URL, "Атлантида", null, 1), "java", "UA/1.0"));

        assertNotNull(error.getMessage());
        assertEquals(1, requests.size());
        assertEquals("/areas", requests.get(0).getPath());
    }

    @Test
    void hhExplicitAreaIdSkipsAreaLookup() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, "{\"items\":[],\"page\":0,\"pages\":0}");
        };
        HhSource source = new HhSource(transport, message -> { });

        List<Vacancy> result = source.search(site("hh", HH_AREA_URL, "Тюмень", 95, 1), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
        assertFalse(requests.get(0).getPath().equals("/areas"));
        assertTrue(requests.get(0).getQuery().contains("area=95"), requests.get(0).toString());
    }

    @Test
    void hhHtmlLogsMalformedCardsOncePerPage() throws Exception {
        var log = new ArrayList<String>();
        String malformed = "<article data-qa=\"vacancy-serp__vacancy\"></article>";
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            if ("api.hh.ru".equals(uri.getHost())) return new SourceSupport.Response(500, "");
            if (uri.getQuery().contains("page=0")) {
                return new SourceSupport.Response(200, hhHtmlCard(701).repeat(2) + malformed.repeat(2));
            }
            if (uri.getQuery().contains("page=1")) {
                return new SourceSupport.Response(200, hhHtmlCard(702) + malformed);
            }
            return new SourceSupport.Response(200, hhHtmlCard(703));
        };
        var source = new HhSource(transport, log::add);

        var result = source.search(site("hh", HH_AREA_URL, null, 95, 3), "java", "UA/1.0");

        assertEquals(List.of("701", "702", "703"), result.stream().map(Vacancy::externalId).toList());
        var htmlLog = log.stream().filter(line -> line.startsWith("HH HTML:")).toList();
        assertEquals(2, htmlLog.size(), htmlLog.toString());
        assertTrue(htmlLog.get(0).contains("карточек: 2") && htmlLog.get(0).contains("page=0"), htmlLog.toString());
        assertTrue(htmlLog.get(1).contains("карточек: 1") && htmlLog.get(1).contains("page=1"), htmlLog.toString());
    }

    @Test
    void hhHtmlLateErrorReturnsPartialResults() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            if ("api.hh.ru".equals(uri.getHost())) return new SourceSupport.Response(500, "");
            if (uri.getQuery().contains("page=0")) return new SourceSupport.Response(200, hhHtmlCard(701));
            throw new IOException("html page 1 failed");
        };
        HhSource source = new HhSource(transport, message -> { });

        List<Vacancy> result = source.search(site("hh", HH_AREA_URL, null, 95, 3), "java", "UA/1.0");

        assertEquals(List.of("701"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(3, requests.size());
    }

    @Test
    void hhHtmlFirstPageErrorPropagates() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            if ("api.hh.ru".equals(uri.getHost())) return new SourceSupport.Response(500, "");
            throw new IOException("html page 0 failed");
        };
        HhSource source = new HhSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site("hh", HH_AREA_URL, null, 95, 2), "java", "UA/1.0"));
        assertNotNull(error.getMessage());
    }

    @Test
    void habrHtmlLateErrorReturnsPartialResults() throws Exception {
        List<String> queries = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            queries.add(uri.getQuery());
            if (uri.getQuery().contains("page=1")) return new SourceSupport.Response(200, habrHtmlCard(801));
            throw new IOException("habr page 2 failed");
        };
        HabrSource source = new HabrSource(transport, message -> { });

        List<Vacancy> result = source.search(site("habr", HABR_URL, null, null, 3), "java", "UA/1.0");

        assertEquals(List.of("801"), result.stream().map(Vacancy::externalId).toList());
        assertEquals(2, queries.size());
        assertTrue(queries.get(0).contains("page=1"), queries.get(0));
        assertTrue(queries.get(1).contains("page=2"), queries.get(1));
    }

    @Test
    void habrHtmlFirstPageErrorPropagates() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            throw new IOException("habr page 1 failed");
        };
        HabrSource source = new HabrSource(transport, message -> { });

        IOException error = assertThrows(IOException.class,
                () -> source.search(site("habr", HABR_URL, null, null, 2), "java", "UA/1.0"));
        assertNotNull(error.getMessage());
    }

    @Test
    void habrNonSuccessStatusOnFirstPagePropagatesHttpStatusException() {
        SourceSupport.Transport transport = (uri, userAgent, accept) -> new SourceSupport.Response(403, "");
        HabrSource source = new HabrSource(transport, message -> { });

        SourceSupport.HttpStatusException error = assertThrows(SourceSupport.HttpStatusException.class,
                () -> source.search(site("habr", HABR_URL, null, null, 2), "java", "UA/1.0"));
        assertEquals(403, error.statusCode());
    }

    @Test
    void habrEmptyFirstPageStopsPagination() throws Exception {
        List<URI> requests = new ArrayList<>();
        SourceSupport.Transport transport = (uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, "<html><body></body></html>");
        };
        HabrSource source = new HabrSource(transport, message -> { });

        List<Vacancy> result = source.search(site("habr", HABR_URL, null, null, 5), "java", "UA/1.0");

        assertTrue(result.isEmpty());
        assertEquals(1, requests.size());
    }

    private static AppConfig.Site site(String type, String url, String area, Integer areaId, int maxPages) {
        return new AppConfig.Site(type, true, url, area, areaId, maxPages);
    }

    private static String hhApiPage(int page, int pages, String... items) {
        return "{\"items\":[" + String.join(",", items) + "],\"page\":" + page + ",\"pages\":" + pages + "}";
    }

    private static String hhHtmlCard(int id) {
        return """
                <html><body>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/%d">Java Developer</a>
                </article>
                </body></html>
                """.formatted(id);
    }

    private static String habrHtmlCard(int id) {
        return """
                <html><body>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/%d">Java Developer</a>
                </div>
                </body></html>
                """.formatted(id);
    }

    private static final class MutableClock extends Clock {
        private volatile Instant instant;
        private final ZoneId zone;

        private MutableClock(Instant instant) {
            this(instant, ZoneOffset.UTC);
        }

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
