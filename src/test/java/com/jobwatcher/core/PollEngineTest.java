package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import com.jobwatcher.source.VacancySource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PollEngineTest {
    @TempDir Path temp;

    @Test
    void disabledAvitoIsSilentAndEnabledAvitoIsAnUnknownSource() throws Exception {
        var logs = new ArrayList<String>();
        try (var engine = new PollEngine(logs::add)) {
            var disabled = engine.poll(config(false));
            assertEquals(0, disabled.failed());
            assertTrue(disabled.sourceTotals().isEmpty());
            assertFalse(logs.stream().anyMatch(line -> line.contains("avito")));

            logs.clear();
            var enabled = engine.poll(config(true));
            assertEquals(0, enabled.failed());
            assertTrue(enabled.sourceTotals().isEmpty());
            assertTrue(logs.contains("Неизвестный тип источника: avito; пропуск"));
        }
    }

    @Test
    void pollProcessesEachCategoryWithOwnQueriesFiltersAndCategoryId() throws Exception {
        var logs = new ArrayList<String>();
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("middle java", true)),
                List.of("java"), List.of("intern"));
        var support = category("support", List.of(new AppConfig.Query("support L3", false)),
                List.of("*support*"), List.of("junior"));
        hh.respond("middle java", List.of(
                vacancy("1", "Java Developer", "Acme"),
                vacancy("2", "Java Intern", "Acme"),
                vacancy("3", "Support Engineer", "Acme")));
        hh.respond("java", List.of(vacancy("1", "Java Developer", "Acme")));
        hh.respond("support l3", List.of(
                vacancy("3", "Support Engineer", "Acme"),
                vacancy("4", "Junior Support", "Acme")));

        try (var engine = new PollEngine(logs::add, Map.of("hh", hh))) {
            var result = engine.poll(config(List.of(java, support), List.of(site("hh"))));

            assertEquals(3, hh.queries().size());
            assertEquals(Set.of("middle java", "java", "support l3"), Set.copyOf(hh.queries()));
            assertEquals(0, result.failed());
            assertEquals(List.of("1", "3"),
                    result.found().stream().map(Vacancy::externalId).toList());
            assertEquals("java", result.found().get(0).category());
            assertEquals("support", result.found().get(1).category());
            assertEquals(Map.of("hh", 2), result.sourceTotals());

            assertEquals(2, result.saved().vacancies().size());
            assertEquals(List.of("1", "3"), result.saved().newlyFound().stream()
                    .map(Vacancy::externalId).toList());
            assertEquals("java", result.saved().newlyFound().get(0).category());
            assertEquals("support", result.saved().newlyFound().get(1).category());

            assertTrue(logs.contains("[java][hh] Запрос: middle java"));
            assertTrue(logs.contains("[java][hh] «middle java»: найдено 3, после фильтров 1"));
            assertTrue(logs.contains("[support][hh] Запрос: support l3"));
            assertTrue(logs.contains("[support][hh] «support l3»: найдено 2, после фильтров 1"));
            assertTrue(logs.contains("Уникальных по категориям: {java=1, support=1}"));
        }
    }

    @Test
    void vacancyMatchingSeveralCategoriesKeepsFirstCategory() throws Exception {
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        var support = category("support", List.of(new AppConfig.Query("support", false)),
                List.of("*support*"), List.of());
        var shared = vacancy("5", "Java Support Engineer", "Acme");
        hh.respond("java", List.of(shared));
        hh.respond("support", List.of(shared));

        try (var engine = new PollEngine(line -> { }, Map.of("hh", hh))) {
            var result = engine.poll(config(List.of(java, support), List.of(site("hh"))));

            assertEquals(2, hh.queries().size());
            assertEquals(Set.of("java", "support"), Set.copyOf(hh.queries()));
            assertEquals(1, result.found().size());
            assertEquals("java", result.found().get(0).category());
            assertEquals(Map.of("hh", 1), result.sourceTotals());
            assertEquals(1, result.saved().vacancies().size());
            assertEquals("java", result.saved().vacancies().get(0).vacancy().category());
        }
    }

    @Test
    void pollHonorsActiveCategoryIdsIncludingEmptyAndNull() throws Exception {
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        var support = category("support", List.of(new AppConfig.Query("support", false)),
                List.of("*support*"), List.of());
        hh.respond("java", List.of(vacancy("1", "Java Developer", "Acme")));
        hh.respond("support", List.of(vacancy("2", "Support Engineer", "Acme")));
        var config = config(List.of(java, support), List.of(site("hh")));

        try (var engine = new PollEngine(line -> { }, Map.of("hh", hh))) {
            var onlySupport = engine.poll(config, List.of("support"));
            assertEquals(List.of("support"), hh.queries());
            assertEquals(1, onlySupport.found().size());
            assertEquals("support", onlySupport.found().get(0).category());

            hh.clearQueries();
            var noneOnEmpty = engine.poll(config, List.of());
            assertTrue(hh.queries().isEmpty());
            assertTrue(noneOnEmpty.found().isEmpty());
            assertEquals(1, noneOnEmpty.saved().vacancies().size());

            hh.clearQueries();
            var allOnNull = engine.poll(config, null);
            assertEquals(2, hh.queries().size());
            assertEquals(Set.of("java", "support"), Set.copyOf(hh.queries()));
            assertEquals(2, allOnNull.found().size());

            hh.clearQueries();
            var unknown = engine.poll(config, List.of("missing"));
            assertTrue(hh.queries().isEmpty());
            assertTrue(unknown.found().isEmpty());
            assertEquals(0, unknown.failed());
            assertTrue(unknown.sourceTotals().isEmpty());
        }
    }

    @Test
    void filtersSourcesAndCategoriesTogetherAndRejectsAnEmptySourceSelection() throws Exception {
        var hh = new StubSource();
        var habr = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)), List.of("java"), List.of());
        var support = category("support", List.of(new AppConfig.Query("support", false)), List.of("*support*"), List.of());
        var config = config(List.of(java, support), List.of(site("hh"), site("habr")));
        habr.respond("support", List.of(vacancy("1", "Support Engineer", "Acme")));
        try (var engine = new PollEngine(line -> { }, Map.of("hh", hh, "habr", habr))) {
            assertEquals(1, engine.poll(config, List.of("support"), List.of("habr")).found().size());
            assertTrue(hh.queries().isEmpty());
            assertEquals(List.of("support"), habr.queries());
            assertTrue(engine.poll(config, null, List.of()).found().isEmpty());
            assertEquals(List.of("support"), habr.queries());
        }
    }

    @Test
    void sourceLabelsKeepOnlyEnabledKnownSourceTypesInConfigOrder() {
        var config = config(List.of(), List.of(
                new AppConfig.Site("habr", true, "https://career.habr.com/", null, null, 2),
                new AppConfig.Site("avito", false, "https://www.avito.ru/", null, null, 2),
                new AppConfig.Site("unknown", true, "https://example.test/", null, null, 2),
                new AppConfig.Site("hh", true, "https://tyumen.hh.ru/", null, null, 2),
                new AppConfig.Site("habr", true, "https://habr.com/", null, null, 2)));
        try (var engine = new PollEngine(line -> { })) {
            var labels = engine.sourceLabels(config);
            assertEquals(List.of("habr", "hh"), List.copyOf(labels.keySet()));
            assertEquals("habr (career.habr.com)", labels.get("habr"));
            assertEquals("hh (tyumen.hh.ru)", labels.get("hh"));
        }
    }

    @Test
    void companiesSourceHasReadableLabelWithoutSiteUrl() {
        var config = config(List.of(), List.of(new AppConfig.Site("companies", true, null, null, null, 2)));
        try (var engine = new PollEngine(line -> { })) {
            assertEquals(Map.of("companies", "Компании (карьерные сайты)"), engine.sourceLabels(config));
        }
    }

    @Test
    void pollContinuesAfterSourceErrorAndCountsFailure() throws Exception {
        var logs = new ArrayList<String>();
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        var support = category("support", List.of(new AppConfig.Query("support", false)),
                List.of("*support*"), List.of());
        hh.respond("java", List.of(vacancy("1", "Java Developer", "Acme")));
        hh.fail("support", new IOException("boom"));

        try (var engine = new PollEngine(logs::add, Map.of("hh", hh))) {
            var result = engine.poll(config(List.of(java, support), List.of(site("hh"))));

            assertEquals(1, result.failed());
            assertEquals(1, result.found().size());
            assertEquals("1", result.found().get(0).externalId());
            assertEquals(Map.of("hh", 1), result.sourceTotals());
            assertEquals(1, result.saved().newlyFound().size());
            assertTrue(logs.contains("[support][hh] Ошибка: java.io.IOException: boom"));
            assertTrue(logs.contains("Цикл завершён: уникальных 1, новых 1, в истории 1, ошибок запросов 1"));
        }
    }

    @Test
    void pollThrowsWhenAllSourceQueriesFail() {
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        hh.fail("java", new RuntimeException("boom"));

        try (var engine = new PollEngine(line -> { }, Map.of("hh", hh))) {
            IOException error = assertThrows(IOException.class,
                    () -> engine.poll(config(List.of(java), List.of(site("hh")))));
            assertEquals("Не удалось опросить ни одного источника", error.getMessage());
        }
    }

    @Test
    void pollPropagatesInterruptedExceptionFromSource() {
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        hh.fail("java", new InterruptedException("stop"));

        try (var engine = new PollEngine(line -> { }, Map.of("hh", hh))) {
            assertThrows(InterruptedException.class,
                    () -> engine.poll(config(List.of(java), List.of(site("hh")))));
        }
    }

    @Test
    void pollWithNoEnabledOrKnownSitesSkipsUnknownAndReturnsEmptyResult() throws Exception {
        var logs = new ArrayList<String>();
        var hh = new StubSource();
        var java = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        var unknown = new AppConfig.Site("unknown", true, "https://unknown.test/", null, null, 1);
        var disabledHh = new AppConfig.Site("hh", false, "https://hh.ru/", null, null, 1);

        try (var engine = new PollEngine(logs::add, Map.of("hh", hh))) {
            var result = engine.poll(config(List.of(java), List.of(unknown, disabledHh)));

            assertTrue(hh.queries().isEmpty());
            assertTrue(result.found().isEmpty());
            assertEquals(0, result.failed());
            assertTrue(result.sourceTotals().isEmpty());
            assertTrue(logs.contains("Неизвестный тип источника: unknown; пропуск"));
            assertFalse(logs.stream().anyMatch(line -> line.contains("Запрос:")));
        }
    }

    @Test
    void pollLimitsConcurrentSourceQueriesToConfiguredConcurrency() throws Exception {
        var category = category("java", List.of(new AppConfig.Query("java", false)), List.of(), List.of());
        var config = config(List.of(category), List.of(site("hh", "https://hh.test/"),
                site("habr", "https://habr.test/"), site("hirehi", "https://hirehi.test/")), 2);
        assertThreeQueriesRunAtMostTwoAtATime(config);
    }

    @Test
    void pollLimitsQueriesToOneHostToDefaultTwoEvenWithSpareGlobalPermits() throws Exception {
        var category = category("java", List.of(new AppConfig.Query("q1", false),
                new AppConfig.Query("q2", false), new AppConfig.Query("q3", false)), List.of(), List.of());
        var config = config(List.of(category), List.of(site("hh")), AppConfig.PollingSettings.defaults().concurrency());
        assertThreeQueriesRunAtMostTwoAtATime(config);
    }

    private void assertThreeQueriesRunAtMostTwoAtATime(AppConfig config) throws Exception {
        var active = new AtomicInteger();
        var maxActive = new AtomicInteger();
        var twoStarted = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var calls = new CopyOnWriteArrayList<String>();
        VacancySource source = (site, query, userAgent) -> {
            calls.add(site.type());
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            twoStarted.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Ожидание release истекло");
                return List.of();
            } finally {
                active.decrementAndGet();
            }
        };
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of("hh", source, "habr", source, "hirehi", source))) {
            Future<PollEngine.Result> future = executor.submit(() -> engine.poll(config));
            try {
                assertTrue(twoStarted.await(5, TimeUnit.SECONDS), "два запроса должны выполняться параллельно");
                assertEquals(2, active.get());
                assertEquals(2, calls.size(), "третий запрос должен ждать свободный permit");
                assertFalse(future.isDone());
                release.countDown();
                var result = future.get(5, TimeUnit.SECONDS);
                assertEquals(3, calls.size());
                assertEquals(2, maxActive.get(), "число активных запросов не должно превышать лимит");
                assertEquals(0, result.failed());
            } finally {
                release.countDown();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void pollSharesLimitForNormalizedHostWithoutBlockingOtherHost() throws Exception {
        var category = category("java", List.of(new AppConfig.Query("java", false)), List.of(), List.of());
        var config = config(List.of(category), List.of(site("hh", "https://EXAMPLE.test.:9443/a"),
                site("habr", "http://example.test/b"), site("hirehi", "https://other.test/")), 2, 1);
        var sharedStarted = new CountDownLatch(1);
        var otherStarted = new CountDownLatch(1);
        var releaseShared = new CountDownLatch(1);
        var sharedActive = new AtomicInteger();
        var maxSharedActive = new AtomicInteger();
        var sharedCalls = new AtomicInteger();
        VacancySource shared = (site, query, userAgent) -> {
            sharedCalls.incrementAndGet();
            maxSharedActive.accumulateAndGet(sharedActive.incrementAndGet(), Math::max);
            sharedStarted.countDown();
            try {
                if (!releaseShared.await(5, TimeUnit.SECONDS)) throw new IOException("Ожидание release истекло");
                return List.of();
            } finally {
                sharedActive.decrementAndGet();
            }
        };
        VacancySource other = (site, query, userAgent) -> {
            otherStarted.countDown();
            return List.of();
        };
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of("hh", shared, "habr", shared, "hirehi", other))) {
            var future = executor.submit(() -> engine.poll(config));
            assertTrue(sharedStarted.await(5, TimeUnit.SECONDS));
            assertTrue(otherStarted.await(5, TimeUnit.SECONDS), "другой хост не должен ждать освобождения общего хоста");
            assertEquals(1, sharedCalls.get());
            releaseShared.countDown();
            var result = future.get(5, TimeUnit.SECONDS);
            assertEquals(0, result.failed());
            assertEquals(2, sharedCalls.get());
            assertEquals(1, maxSharedActive.get());
            assertEquals(List.of("hh", "habr", "hirehi"), List.copyOf(result.sourceTotals().keySet()));
        } finally {
            releaseShared.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void pollSharesOverrideOfFiveAndStillCapsDefaultHostAtTwoAndOverallAtEight() throws Exception {
        var config = config(List.of(sixQueries()), List.of(
                site("hh", "https://EXAMPLE.test.:9443/a"),
                site("habr", "http://example.test/b", 5),
                site("hirehi", "https://default.test/"),
                site("dreamjob", "https://single.test/", 1)), 8, 2);
        var shared = new BlockingSource(5);
        var fallback = new BlockingSource(2);
        var single = new BlockingSource(1);
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of(
                "hh", shared, "habr", shared, "hirehi", fallback, "dreamjob", single))) {
            var future = executor.submit(() -> engine.poll(config));
            shared.awaitCapacity();
            fallback.awaitCapacity();
            single.awaitCapacity();
            assertEquals(8, shared.active.get() + fallback.active.get() + single.active.get());

            single.assertCapacityNotExceeded();
            single.release();
            shared.assertCapacityNotExceeded();
            fallback.assertCapacityNotExceeded();
            shared.release();
            fallback.release();

            assertEquals(0, future.get(5, TimeUnit.SECONDS).failed());
            assertEquals(12, shared.calls.get());
            assertEquals(6, fallback.calls.get());
            assertEquals(6, single.calls.get());
            assertEquals(5, shared.peak.get());
            assertEquals(2, fallback.peak.get());
            assertEquals(1, single.peak.get());
        } finally {
            shared.release();
            fallback.release();
            single.release();
            executor.shutdownNow();
        }
    }

    @Test
    void pollCapsTotalAtEightEvenWhenHostLimitsAllowMore() throws Exception {
        var config = config(List.of(sixQueries()), List.of(site("hh", "https://hh.test/", 5),
                site("habr", "https://habr.test/", 5)), 8, 2);
        var combined = new BlockingSource(8);
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of("hh", combined, "habr", combined))) {
            var future = executor.submit(() -> engine.poll(config));
            combined.awaitCapacity();
            combined.assertCapacityNotExceeded();
            combined.release();
            assertEquals(0, future.get(5, TimeUnit.SECONDS).failed());
            assertEquals(12, combined.calls.get());
            assertEquals(8, combined.peak.get());
        } finally {
            combined.release();
            executor.shutdownNow();
        }
    }

    @Test
    void pollIgnoresUnselectedOverrideOnSameHostAndAllowsLimitBelowDefault() throws Exception {
        var config = config(List.of(sixQueries()), List.of(site("hh", "https://EXAMPLE.test./", 5),
                site("habr", "https://example.test/", 1)), 8, 2);
        var selected = new BlockingSource(1);
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of("hh", new StubSource(), "habr", selected))) {
            var future = executor.submit(() -> engine.poll(config, null, List.of("habr")));
            selected.awaitCapacity();
            selected.assertCapacityNotExceeded();
            selected.release();
            var result = future.get(5, TimeUnit.SECONDS);
            assertEquals(Map.of("habr", 0), result.sourceTotals());
            assertEquals(0, result.failed());
            assertEquals(6, selected.calls.get());
            assertEquals(1, selected.peak.get());
        } finally {
            selected.release();
            executor.shutdownNow();
        }
    }

    @Test
    void pollReleasesPermitAfterErrorsAndCompletesRemainingQueries() throws Exception {
        var logs = new CopyOnWriteArrayList<String>();
        var hh = new StubSource();
        var category = category("java", List.of(
                new AppConfig.Query("io", false),
                new AppConfig.Query("runtime", false),
                new AppConfig.Query("ok1", false),
                new AppConfig.Query("ok2", false)), List.of(), List.of());
        hh.fail("io", new IOException("io boom"));
        hh.fail("runtime", new RuntimeException("runtime boom"));
        hh.respond("ok1", List.of(vacancy("1", "Java One", "Acme")));
        hh.respond("ok2", List.of(vacancy("2", "Java Two", "Acme")));
        var config = config(List.of(category), List.of(site("hh")), 1);
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(logs::add, Map.of("hh", hh))) {
            Future<PollEngine.Result> future = executor.submit(() -> engine.poll(config));
            try {
                var result = future.get(5, TimeUnit.SECONDS);
                assertEquals(2, result.failed());
                assertEquals(List.of("1", "2"), result.found().stream().map(Vacancy::externalId).toList());
                assertEquals(Map.of("hh", 2), result.sourceTotals());
                assertEquals(List.of("1", "2"),
                        result.saved().newlyFound().stream().map(Vacancy::externalId).toList());
                assertEquals(4, hh.queries().size());
                assertEquals(Set.of("io", "runtime", "ok1", "ok2"), Set.copyOf(hh.queries()));
                assertTrue(logs.contains("[java][hh] Ошибка: java.io.IOException: io boom"));
                assertTrue(logs.contains("[java][hh] Ошибка: java.lang.RuntimeException: runtime boom"));
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void concurrentCompletionPreservesDeterministicCategoryDedupAndMergeOrder() throws Exception {
        var shared = vacancy("7", "Java Shared", "Acme");
        var alphaOnly = vacancy("1", "Java Alpha", "Acme");
        var betaOnly = vacancy("2", "Java Beta", "Acme");
        var fastCompleted = new CountDownLatch(1);
        var alphaStarted = new CountDownLatch(1);
        var queries = new CopyOnWriteArrayList<String>();
        VacancySource source = (site, query, userAgent) -> {
            queries.add(query);
            if (query.equals("fast java")) {
                if (!alphaStarted.await(5, TimeUnit.SECONDS)) throw new IOException("Медленный запрос не стартовал");
                return List.of(shared, betaOnly);
            }
            alphaStarted.countDown();
            if (!fastCompleted.await(5, TimeUnit.SECONDS)) throw new IOException("Быстрый запрос не обработан");
            return List.of(shared, alphaOnly);
        };
        var alpha = category("alpha", List.of(new AppConfig.Query("slow java", false)), List.of(), List.of());
        var beta = category("beta", List.of(new AppConfig.Query("fast java", false)), List.of(), List.of());
        var config = config(List.of(alpha, beta), List.of(site("hh")), 2);

        try (var engine = new PollEngine(line -> {
            if (line.startsWith("[beta][hh] «fast java»:")) fastCompleted.countDown();
        }, Map.of("hh", source))) {
            var result = engine.poll(config);

            assertEquals(2, queries.size());
            assertEquals(Set.of("slow java", "fast java"), Set.copyOf(queries));
            assertEquals(List.of("7", "1", "2"),
                    result.found().stream().map(Vacancy::externalId).toList());
            assertEquals(List.of("alpha", "alpha", "beta"),
                    result.found().stream().map(Vacancy::category).toList());
            assertEquals(Map.of("hh", 3), result.sourceTotals());
            assertEquals(3, result.saved().vacancies().size());
            assertEquals(List.of("7", "1", "2"),
                    result.saved().newlyFound().stream().map(Vacancy::externalId).toList());
            var storedShared = result.saved().vacancies().stream()
                    .filter(stored -> stored.vacancy().key().equals(shared.key())).findFirst().orElseThrow();
            assertEquals("alpha", storedShared.vacancy().category());
        }
    }

    @Test
    void interruptionFromLaterTaskCancelsEarlierTaskWithoutStoringPartialResults() throws Exception {
        var firstStarted = new CountDownLatch(1);
        var firstInterrupted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        VacancySource source = (site, query, userAgent) -> {
            if (query.equals("cancel")) {
                if (!firstStarted.await(5, TimeUnit.SECONDS)) throw new IOException("Первый запрос не стартовал");
                throw new InterruptedException("stop");
            }
            firstStarted.countDown();
            try {
                releaseFirst.await();
                return List.of(vacancy("1", "Java", "Acme"));
            } catch (InterruptedException ex) {
                firstInterrupted.countDown();
                throw ex;
            }
        };
        var category = category("java", List.of(new AppConfig.Query("first", false),
                new AppConfig.Query("cancel", false)), List.of(), List.of());
        var config = config(List.of(category), List.of(site("hh")), 2, 2);
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of("hh", source))) {
            var future = executor.submit(() -> engine.poll(config));
            var failure = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof InterruptedException);
            assertTrue(firstInterrupted.await(5, TimeUnit.SECONDS));
            assertFalse(Files.exists(temp.resolve("vacancies.json")));
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void closeInterruptsActivePollCancelsWorkersAndRejectsLaterPolls() throws Exception {
        var started = new CountDownLatch(1);
        var workerInterrupted = new CountDownLatch(1);
        var calls = new AtomicInteger();
        VacancySource blocking = (site, query, userAgent) -> {
            calls.incrementAndGet();
            started.countDown();
            try {
                new CountDownLatch(1).await();
                return List.of();
            } catch (InterruptedException e) {
                workerInterrupted.countDown();
                throw e;
            }
        };
        var category = category("java", List.of(
                new AppConfig.Query("q1", false),
                new AppConfig.Query("q2", false)), List.of(), List.of());
        var config = config(List.of(category), List.of(site("hh"), site("habr", "https://other.test/")), 1, 1);
        var engine = new PollEngine(line -> { }, Map.of("hh", blocking, "habr", blocking));
        var executor = Executors.newSingleThreadExecutor();
        try {
            Future<PollEngine.Result> future = executor.submit(() -> engine.poll(config));
            assertTrue(started.await(5, TimeUnit.SECONDS), "опрос должен начаться");
            engine.close();
            ExecutionException error = assertThrows(ExecutionException.class,
                    () -> future.get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause() instanceof InterruptedException,
                    () -> "ожидается InterruptedException, получено: " + error.getCause());
            assertTrue(workerInterrupted.await(5, TimeUnit.SECONDS), "воркер должен быть прерван");
            assertEquals(1, calls.get(), "ожидающие задачи не должны обратиться к адаптеру после отмены");
            assertFalse(Files.exists(temp.resolve("vacancies.json")));
            IllegalStateException closed = assertThrows(IllegalStateException.class, () -> engine.poll(config));
            assertEquals("Опрос недоступен", closed.getMessage());
            engine.close();
        } finally {
            engine.close();
            executor.shutdownNow();
        }
    }

    @Test
    void pollRejectsConcurrentCycleWhileAnotherIsRunning() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        VacancySource blocking = (site, query, userAgent) -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Ожидание release истекло");
            return List.of();
        };
        var category = category("java", List.of(new AppConfig.Query("java", false)),
                List.of("java"), List.of());
        var config = config(List.of(category), List.of(site("hh")), 1);
        var executor = Executors.newSingleThreadExecutor();
        try (var engine = new PollEngine(line -> { }, Map.of("hh", blocking))) {
            Future<PollEngine.Result> future = executor.submit(() -> engine.poll(config));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                IllegalStateException error = assertThrows(IllegalStateException.class,
                        () -> engine.poll(config));
                assertEquals("Опрос недоступен", error.getMessage());
                release.countDown();
                var result = future.get(5, TimeUnit.SECONDS);
                assertEquals(0, result.failed());
            } finally {
                release.countDown();
                executor.shutdownNow();
            }
        }
    }

    private AppConfig config(boolean enabled) {
        var site = new AppConfig.Site("avito", enabled, "https://www.avito.ru/tyumen/vakansii", null, null, 2);
        return new AppConfig(Duration.ofHours(12), false, List.of(new AppConfig.Query("java", false)),
                List.of(), List.of(site), new AppConfig.Filters(List.of(), List.of(), List.of()), false,
                "JobWatcher", temp);
    }

    private AppConfig config(List<AppConfig.Category> categories, List<AppConfig.Site> sites) {
        return config(categories, sites, 4);
    }

    private AppConfig config(List<AppConfig.Category> categories, List<AppConfig.Site> sites, int concurrency) {
        return config(categories, sites, new AppConfig.PollingSettings(concurrency));
    }

    private AppConfig config(List<AppConfig.Category> categories, List<AppConfig.Site> sites, int concurrency, int maxPerHost) {
        return config(categories, sites, new AppConfig.PollingSettings(concurrency, maxPerHost));
    }

    private AppConfig config(List<AppConfig.Category> categories, List<AppConfig.Site> sites, AppConfig.PollingSettings polling) {
        return new AppConfig(Duration.ofHours(12), false, List.of(), List.of("middle", "senior"), sites,
                new AppConfig.Filters(List.of(), List.of(), List.of("Bad Corp")), false,
                "JobWatcher", temp, categories, AppConfig.HttpSettings.defaults(),
                polling, AppConfig.UiSettings.defaults(),
                new AppConfig.NotificationSettings(false, 8, 3, 200));
    }

    private static AppConfig.Category category(String id, List<AppConfig.Query> queries,
                                               List<String> include, List<String> exclude) {
        return new AppConfig.Category(id, id.toUpperCase(), queries, include, exclude);
    }

    private static AppConfig.Site site(String type) {
        return site(type, "https://example.test/");
    }

    private static AppConfig.Site site(String type, String url) {
        return new AppConfig.Site(type, true, url, null, null, 1);
    }

    private static AppConfig.Site site(String type, String url, int maxParallel) {
        return new AppConfig.Site(type, true, url, null, null, 1, null, null, null, null, null, true, maxParallel);
    }

    private static AppConfig.Category sixQueries() {
        return category("java", IntStream.rangeClosed(1, 6).mapToObj(i -> new AppConfig.Query("q" + i, false))
                .toList(), List.of(), List.of());
    }

    private static final class BlockingSource implements VacancySource {
        private final int capacity;
        private final CountDownLatch capacityReached;
        private final CountDownLatch capacityExceeded = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();
        private final AtomicInteger calls = new AtomicInteger();

        BlockingSource(int capacity) {
            this.capacity = capacity;
            capacityReached = new CountDownLatch(capacity);
        }

        void awaitCapacity() throws InterruptedException {
            assertTrue(capacityReached.await(5, TimeUnit.SECONDS), "Запросы не достигли ожидаемого параллелизма");
        }

        void release() {
            release.countDown();
        }

        void assertCapacityNotExceeded() throws InterruptedException {
            assertFalse(capacityExceeded.await(200, TimeUnit.MILLISECONDS), "Превышен лимит параллелизма: " + capacity);
        }

        @Override
        public List<Vacancy> search(AppConfig.Site site, String query, String userAgent) throws InterruptedException {
            calls.incrementAndGet();
            int current = active.incrementAndGet();
            peak.accumulateAndGet(current, Math::max);
            if (current > capacity) capacityExceeded.countDown();
            capacityReached.countDown();
            try {
                release.await();
                return List.of();
            } finally {
                active.decrementAndGet();
            }
        }
    }

    private static Vacancy vacancy(String externalId, String title, String company) {
        return new Vacancy("hh", externalId, title, company, "100 000 RUB", "Тюмень", null,
                "https://hh.ru/vacancy/" + externalId, "query", "middle", "", null);
    }

    private static final class StubSource implements VacancySource {
        private final List<String> queries = new CopyOnWriteArrayList<>();
        private final Map<String, List<Vacancy>> responses = new ConcurrentHashMap<>();
        private final Map<String, Exception> errors = new ConcurrentHashMap<>();

        void respond(String query, List<Vacancy> vacancies) {
            responses.put(query, vacancies);
        }

        void fail(String query, Exception error) {
            errors.put(query, error);
        }

        List<String> queries() {
            return List.copyOf(queries);
        }

        void clearQueries() {
            queries.clear();
        }

        @Override
        public List<Vacancy> search(AppConfig.Site site, String query, String userAgent)
                throws IOException, InterruptedException {
            queries.add(query);
            Exception error = errors.get(query);
            if (error instanceof IOException io) throw io;
            if (error instanceof InterruptedException interrupted) throw interrupted;
            if (error instanceof RuntimeException runtime) throw runtime;
            if (error != null) throw new IOException(error);
            return responses.getOrDefault(query, List.of());
        }
    }
}
