package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CompaniesSourceTest {
    @TempDir Path temp;

    @Test
    void searchesTemplatesAndIsolatesFailures() throws Exception {
        var site = site("""
                - {id: y, name: Яндекс, template: yandex, url: 'https://yandex.ru/jobs/'}
                - {id: unknown, name: Unknown, template: missing, url: 'https://unknown.example/'}
                - {id: blocked, name: Blocked, template: mts, url: 'https://blocked.example/'}
                - {id: m, name: МТС, template: mts, url: 'https://job.mts.ru/', maxPages: 2}
                - {id: t, name: Москва, template: talent_mos, url: 'https://talent.mos.ru/', maxPages: 4}
                - {id: disabled, enabled: false}
                """, null);
        var calls = new ArrayList<URI>();
        var log = new ArrayList<String>();
        var source = new CompaniesSource((uri, ua, accept) -> {
            calls.add(uri);
            return switch (uri.getHost()) {
                case "yandex.ru" -> ok("""
                        <article class="VacancySnippet-module__A__wrapper">
                          <h2><a href="/jobs/vacancies/java-123?from=feed">Java-разработчик</a></h2>
                          <div class="VacancySnippet-module__A__body"><p>Позиция middle</p></div>
                          <a href="/jobs/vacancies/city_moscow">Москва</a>
                        </article>
                        """);
                case "job.mts.ru" -> ok("""
                        <a class="vacancy-card" href="/vacancy/%d">
                          <div class="vacancy-card__title">Java MTS</div>
                          <div class="vacancy-card__date">21 декабря 2026 г.</div>
                          <div class="vacancy-card__salary">100 000 ₽</div>
                          <div class="vacancy-card__label">Senior</div>
                        </a>
                        """.formatted(uri.getQuery().contains("page=2") ? 124 : 123));
                case "talent.mos.ru" -> ok(("""
                        <div class="hh-vacancies-list-item">
                          <div class="hh-vacancies-list-item__name"><a href="/all-vacancies/vacancy.php?id=123&amp;tracking=1#top">Инженер</a></div>
                          <div class="hh-vacancies-list-item__employer">Мосводосток</div>
                          <div class="hh-vacancies-list-item__date">25.12.26</div>
                        </div>
                        """).repeat(2) + """
                        <div class="hh-vacancies-list-item"><div class="hh-vacancies-list-item__name">
                          <a href="https://example.com/all-vacancies/vacancy.php?id=456">Внешняя</a>
                        </div></div>
                        """);
                default -> new SourceSupport.Response(403, "");
            };
        }, log::add);

        var result = source.search(site, "Java Lead", "unused");
        assertEquals(List.of("y:123", "m:123", "m:124", "t:123"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("Москва", result.getFirst().city());
        assertEquals("middle", result.getFirst().level());
        assertEquals("100 000 ₽", result.get(1).salary());
        assertEquals("senior", result.get(1).level());
        assertEquals(Instant.parse("2026-12-20T21:00:00Z"), result.get(1).publishedAt());
        assertEquals("https://talent.mos.ru/all-vacancies/vacancy.php?id=123", result.getLast().url());
        assertEquals("Мосводосток", result.getLast().company());
        assertEquals("Москва", result.getLast().city());
        assertEquals(Instant.parse("2026-12-24T21:00:00Z"), result.getLast().publishedAt());
        assertEquals(List.of(
                "https://yandex.ru/jobs/vacancies?text=Java%20Lead",
                "https://blocked.example/vacancies?search=Java%20Lead",
                "https://job.mts.ru/vacancies?search=Java%20Lead",
                "https://job.mts.ru/vacancies?search=Java%20Lead&page=2",
                "https://talent.mos.ru/all-vacancies/search.php?q=Java%20Lead&PAGEN_1=1",
                "https://talent.mos.ru/all-vacancies/search.php?q=Java%20Lead&PAGEN_1=2"), calls.stream().map(URI::toString).toList());
        assertTrue(log.stream().anyMatch(x -> x.startsWith("[companies:unknown] Ошибка: ") && x.contains("Неизвестный шаблон")));
        assertTrue(log.stream().anyMatch(x -> x.startsWith("[companies:blocked] Ошибка: ") && x.contains("HTTP 403")));
    }

    @Test
    void coalescesSelectelListingAndPreservesCurrentQueryWithoutPrefilter() throws Exception {
        var site = site("""
                - {id: selectel, name: Selectel, template: selectel, url: 'https://selectel.ru/'}
                """, null);
        var calls = new AtomicInteger();
        var clock = new AtomicLong();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var source = new CompaniesSource((uri, ua, accept) -> {
            calls.incrementAndGet();
            assertEquals(URI.create("https://selectel.ru/careers/all/"), uri);
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Тест не разблокировал запрос");
            return ok("""
                    <a class="widget-link" href="/careers/all/vacancy/999/">Не листинг</a>
                    <div class="vacancies__cards"><div class="card">
                      <div class="card-body"><h4>Аналитик</h4></div>
                      <a class="card__btn" href="/careers/all/vacancy/123/">Подробнее</a>
                    </div></div>
                    """);
        }, ignored -> { }, Duration.ofSeconds(30), clock::get);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> source.search(site, "java", "unused"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var two = pool.submit(() -> source.search(site, "python", "unused"));
            release.countDown();
            assertEquals("java", one.get(5, TimeUnit.SECONDS).getFirst().query());
            var second = two.get(5, TimeUnit.SECONDS);
            assertEquals(List.of("selectel:123"), second.stream().map(Vacancy::externalId).toList());
            assertEquals("python", second.getFirst().query());
        }
        assertEquals(1, calls.get());
        clock.set(Duration.ofSeconds(30).toNanos());
        source.search(site, "java", "unused");
        assertEquals(2, calls.get());
    }

    @Test
    void customTemplateAndBuiltinOverrideRequireNoJavaChanges() throws Exception {
        var dir = Files.createDirectories(temp.resolve("templates/companies"));
        Files.writeString(dir.resolve("custom.json"), """
                {"listingPath":"/careers", "cardSelector":"a.role", "vacancyPathRegex":"/r/(.+)", "fields":{"title":""}}
                """);
        Files.writeString(dir.resolve("selectel.json"), """
                {"fields":{"title":{"selector":"a.card__btn","attribute":"title"}}}
                """);
        var site = site("""
                - {id: custom, name: Custom, template: custom, url: 'https://example.com/'}
                - {id: selectel, name: Selectel, template: selectel, url: 'https://selectel.ru/'}
                """, dir.getParent());
        var source = new CompaniesSource((uri, ua, accept) -> "example.com".equals(uri.getHost())
                ? ok("<a class=role href='/r/1'>Custom position</a>")
                : ok("<div class=vacancies__cards><div class=card><a class=card__btn title='Override position' href='/careers/all/vacancy/1/'>Link</a></div></div>"),
                ignored -> { });
        assertEquals(List.of("Custom position", "Override position"), source.search(site, "", "").stream().map(Vacancy::title).toList());
    }

    private Site site(String entries, Path templates) throws Exception {
        var file = temp.resolve("companies.yaml");
        Files.writeString(file, "companies:\n" + entries.indent(2));
        return new Site("companies", true, "", null, null, 0, null, null, null, null, templates, false, null, file);
    }

    private static SourceSupport.Response ok(String body) {
        return new SourceSupport.Response(200, body);
    }
}
