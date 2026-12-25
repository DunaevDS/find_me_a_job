package com.jobwatcher.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VacancyStoreTest {
    private static final Instant T1 = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-01-01T11:00:00Z");
    private static final Instant PUBLISHED_1 = Instant.parse("2025-12-01T00:00:00Z");
    private static final Instant PUBLISHED_2 = Instant.parse("2025-12-02T00:00:00Z");

    @TempDir
    Path tempDir;

    private static Vacancy vacancy(String source, String externalId, String title, String company,
                                   Instant publishedAt, String query) {
        return new Vacancy(source, externalId, title, company, "100 000 RUB", "Moscow", publishedAt,
                "https://example.test/" + source + "/" + externalId, query, "middle", "Java", "java");
    }

    @Test
    void constructorAndLoadOnMissingDirectoryReturnEmptyWithoutCreatingStorageFiles() throws IOException {
        Path dataDir = tempDir.resolve("missing/data");
        VacancyStore store = new VacancyStore(dataDir);

        assertTrue(store.load().isEmpty());
        assertFalse(Files.exists(dataDir.resolve("vacancies.json")));
        assertFalse(Files.exists(dataDir.resolve("vacancies.csv")));
    }

    @Test
    void mergeStoresNewVacanciesAndReturnsNewlyFound() throws IOException {
        VacancyStore store = new VacancyStore(tempDir.resolve("data"));
        Vacancy v1 = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Vacancy v2 = vacancy("habr", "1", "QA Engineer", "Beta", PUBLISHED_1, "q2");

        VacancyStore.MergeResult result = store.merge(List.of(v1, v2), T1);

        assertEquals(2, result.vacancies().size());
        assertEquals(List.of(v1, v2), result.newlyFound());
        assertNull(result.csvWarning());
        StoredVacancy first = result.vacancies().get(0);
        assertEquals(v1, first.vacancy());
        assertEquals(T1, first.firstSeenAt());
        assertEquals(T1, first.lastSeenAt());
        assertTrue(first.isNew());
        StoredVacancy second = result.vacancies().get(1);
        assertEquals(v2, second.vacancy());
        assertEquals(T1, second.firstSeenAt());
        assertEquals(T1, second.lastSeenAt());
        assertTrue(second.isNew());
    }

    @Test
    void mergeUpdatesExistingKeepsOrderFirstSeenFirstQueryAndPersistence() throws IOException {
        Path dataDir = tempDir.resolve("data");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v1 = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Vacancy v2 = vacancy("habr", "1", "QA Engineer", "Beta", PUBLISHED_1, "q2");
        store.merge(List.of(v1, v2), T1);

        Vacancy v1Updated = vacancy("hh", "1", "Senior Java Developer", "Acme Two", PUBLISHED_2, "q-new");
        Vacancy v3 = vacancy("hh", "3", "DevOps", "Gamma", PUBLISHED_2, "q3");
        VacancyStore.MergeResult result = store.merge(List.of(v1Updated, v3), T2);

        assertEquals(3, result.vacancies().size());
        assertEquals(List.of(v3), result.newlyFound());

        Vacancy expectedV1 = vacancy("hh", "1", "Senior Java Developer", "Acme Two", PUBLISHED_2, "q1");
        StoredVacancy updated = result.vacancies().get(0);
        assertEquals(expectedV1, updated.vacancy());
        assertEquals(T1, updated.firstSeenAt());
        assertEquals(T2, updated.lastSeenAt());
        assertTrue(updated.isNew());

        StoredVacancy untouched = result.vacancies().get(1);
        assertEquals(v2, untouched.vacancy());
        assertEquals(T1, untouched.firstSeenAt());
        assertEquals(T1, untouched.lastSeenAt());
        assertTrue(untouched.isNew());

        StoredVacancy added = result.vacancies().get(2);
        assertEquals(v3, added.vacancy());
        assertEquals(T2, added.firstSeenAt());
        assertEquals(T2, added.lastSeenAt());
        assertTrue(added.isNew());

        assertEquals(result.vacancies(), new VacancyStore(dataDir).load());
    }

    @Test
    void mergeReplacesBlankPreviousQueryAndDeduplicatesInput() throws IOException {
        VacancyStore store = new VacancyStore(tempDir.resolve("data"));
        Vacancy first = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "   ");
        Vacancy second = vacancy("hh", "1", "Java Updated", "Acme", PUBLISHED_2, "fresh query");

        VacancyStore.MergeResult result = store.merge(List.of(first, second), T1);

        assertEquals(1, result.vacancies().size());
        assertEquals(List.of(second), result.newlyFound());
        Vacancy stored = result.vacancies().get(0).vacancy();
        assertEquals("Java Updated", stored.title());
        assertEquals("fresh query", stored.query());
        assertEquals(T1, result.vacancies().get(0).firstSeenAt());
        assertEquals(T1, result.vacancies().get(0).lastSeenAt());
        assertTrue(result.vacancies().get(0).isNew());
    }

    @Test
    void mergeKeepsNonBlankFirstQueryWhenSameKeySeenTwiceInOneBatch() throws IOException {
        VacancyStore store = new VacancyStore(tempDir.resolve("data"));
        Vacancy first = vacancy("hh", "2", "Java Developer", "Acme", PUBLISHED_1, "first").withCategory("backend");
        Vacancy second = vacancy("hh", "2", "Java Updated", "Acme Two", PUBLISHED_2, "second").withCategory("qa");

        VacancyStore.MergeResult result = store.merge(List.of(first, second), T1);

        Vacancy expected = vacancy("hh", "2", "Java Updated", "Acme Two", PUBLISHED_2, "first")
                .withCategory("backend");
        assertEquals(1, result.vacancies().size());
        assertEquals(expected, result.vacancies().get(0).vacancy());
        assertEquals(List.of(expected), result.newlyFound());
    }

    @Test
    void markViewedClearsOnlySelectedNewFlagsPersistsAndKeepsFirstAndLastSeen() throws IOException {
        Path dataDir = tempDir.resolve("data");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v1 = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Vacancy v2 = vacancy("hh", "2", "DevOps", "Gamma", PUBLISHED_2, "q2");
        store.merge(List.of(v1, v2), T1);
        store.merge(List.of(v1), T2);

        var result = store.markViewedWithResult(List.of(v1.key(), v1.key(), "hh:missing"));

        assertEquals(1, result.markedCount());
        assertNull(result.csvWarning());
        assertEquals(List.of(new StoredVacancy(v1, T1, T2, false), new StoredVacancy(v2, T1, T1, true)),
                result.vacancies());
        assertEquals(result.vacancies(), new VacancyStore(dataDir).load());

        String csv = Files.readString(dataDir.resolve("vacancies.csv"), StandardCharsets.UTF_8);
        assertTrue(csv.contains("hh;Java;Нет;Java Developer"), "в CSV должно быть Нет для просмотренной");
        assertTrue(csv.contains("hh;Java;Да;DevOps"), "в CSV должно быть Да для невыбранной");

        Vacancy v3 = vacancy("hh", "3", "QA", "Beta", PUBLISHED_2, "q3");
        VacancyStore.MergeResult again = store.merge(List.of(v1, v3), T2);

        assertEquals(List.of(v3), again.newlyFound());
        assertEquals(List.of(new StoredVacancy(v1, T1, T2, false), new StoredVacancy(v2, T1, T1, true),
                new StoredVacancy(v3, T2, T2, true)), again.vacancies());
    }

    @Test
    void setViewedFalseRestoresOnlySelectedFlagsWithoutChangingTimestampsOrDeliveryHistory() throws IOException {
        Path dataDir = tempDir.resolve("restore-unread");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy first = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Vacancy second = vacancy("hh", "2", "DevOps", "Gamma", PUBLISHED_2, "q2");
        var keys = List.of(first.key(), second.key());
        store.merge(List.of(first, second), T1);
        store.merge(List.of(first), T2);
        store.markNotified(keys, "telegram");
        store.setViewed(keys, true);

        var selected = List.of(first.key(), first.key(), "hh:missing");
        var result = store.setViewed(selected, false);

        assertEquals(1, result.markedCount());
        assertNull(result.csvWarning());
        assertEquals(List.of(new StoredVacancy(first, T1, T2, true, Set.of("telegram")),
                new StoredVacancy(second, T1, T1, false, Set.of("telegram"))), result.vacancies());
        assertEquals(result.vacancies(), new VacancyStore(dataDir).load());
        Path jsonPath = dataDir.resolve("vacancies.json");
        Path csvPath = dataDir.resolve("vacancies.csv");
        assertTrue(Files.readString(csvPath, StandardCharsets.UTF_8).contains("hh;Java;Да;Java Developer"));
        Files.setLastModifiedTime(jsonPath, FileTime.from(T1));
        Files.setLastModifiedTime(csvPath, FileTime.from(T1));
        FileTime jsonTime = Files.getLastModifiedTime(jsonPath);
        FileTime csvTime = Files.getLastModifiedTime(csvPath);

        var repeated = store.setViewed(selected, false);

        assertEquals(0, repeated.markedCount());
        assertEquals(result.vacancies(), repeated.vacancies());
        assertNull(repeated.csvWarning());
        assertEquals(jsonTime, Files.getLastModifiedTime(jsonPath));
        assertEquals(csvTime, Files.getLastModifiedTime(csvPath));
    }

    @Test
    void mergeEmptyListCreatesEmptyStorage() throws IOException {
        Path dataDir = tempDir.resolve("empty");
        VacancyStore store = new VacancyStore(dataDir);

        VacancyStore.MergeResult result = store.merge(List.of(), T1);

        assertTrue(result.vacancies().isEmpty());
        assertTrue(result.newlyFound().isEmpty());
        assertTrue(store.load().isEmpty());
        assertTrue(Files.isRegularFile(dataDir.resolve("vacancies.json")));
        assertTrue(Files.isRegularFile(dataDir.resolve("vacancies.csv")));
    }

    @Test
    void markViewedOnMissingStoreKeepsLockWithoutCreatingStorageFiles() throws IOException {
        Path dataDir = tempDir.resolve("fresh/data");
        VacancyStore store = new VacancyStore(dataDir);

        var result = store.markViewedWithResult(List.of("hh:missing"));

        assertTrue(result.vacancies().isEmpty());
        assertEquals(0, result.markedCount());
        assertNull(result.csvWarning());
        assertTrue(Files.isRegularFile(dataDir.resolve(".lock")));
        assertFalse(Files.exists(dataDir.resolve("vacancies.json")));
        assertFalse(Files.exists(dataDir.resolve("vacancies.csv")));
    }

    @Test
    void markViewedWithEmptyUnknownOrAlreadyViewedKeysDoesNotRewriteFiles() throws IOException {
        Path dataDir = tempDir.resolve("mark-no-op");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy viewed = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Vacancy unread = vacancy("hh", "2", "DevOps", "Gamma", PUBLISHED_2, "q2");
        store.merge(List.of(viewed, unread), T1);
        var before = store.markViewedWithResult(List.of(viewed.key())).vacancies();
        Path jsonPath = dataDir.resolve("vacancies.json");
        Path csvPath = dataDir.resolve("vacancies.csv");
        FileTime oldTime = FileTime.from(T1);
        Files.setLastModifiedTime(jsonPath, oldTime);
        Files.setLastModifiedTime(csvPath, oldTime);
        FileTime jsonTime = Files.getLastModifiedTime(jsonPath);
        FileTime csvTime = Files.getLastModifiedTime(csvPath);

        for (List<String> keys : List.of(List.<String>of(), List.of("hh:missing"), List.of(viewed.key()))) {
            var result = store.markViewedWithResult(keys);

            assertEquals(0, result.markedCount());
            assertNull(result.csvWarning());
            assertEquals(before, result.vacancies());
            assertEquals(jsonTime, Files.getLastModifiedTime(jsonPath));
            assertEquals(csvTime, Files.getLastModifiedTime(csvPath));
        }
    }

    @Test
    void storedVacancyCopiesChannelsAndRetainsOldConstructor() {
        Vacancy v = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        var channels = new HashSet<>(Set.of("telegram"));
        var stored = new StoredVacancy(v, T1, T2, true, channels);
        channels.add("email");

        assertEquals(Set.of("telegram"), stored.notifiedChannels());
        assertThrows(UnsupportedOperationException.class, () -> stored.notifiedChannels().add("email"));
        assertTrue(new StoredVacancy(v, T1, T2, true).notifiedChannels().isEmpty());
    }

    @Test
    void markNotifiedPreservesVacanciesAndExportsChannelsSorted() throws IOException {
        Path dataDir = tempDir.resolve("notifications");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy first = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Vacancy second = vacancy("hh", "2", "DevOps", "Gamma", PUBLISHED_2, "q2");
        Vacancy third = vacancy("hh", "3", "QA", "Beta", PUBLISHED_2, "q3");
        store.merge(List.of(first, second, third), T1);
        store.merge(List.of(first), T2);
        store.markViewedWithResult(List.of(second.key()));

        var initial = store.markNotified(List.of(second.key(), first.key(), first.key(), "hh:missing"), "telegram");
        assertEquals(2, initial.markedCount());
        assertNull(initial.csvWarning());
        var result = store.markNotified(List.of(first.key()), "email");
        assertEquals(1, result.markedCount());
        assertNull(result.csvWarning());
        assertEquals(List.of(new StoredVacancy(first, T1, T2, true, Set.of("email", "telegram")),
                new StoredVacancy(second, T1, T1, false, Set.of("telegram")),
                new StoredVacancy(third, T1, T1, true)), result.vacancies());
        assertEquals(result.vacancies(), new VacancyStore(dataDir).load());

        JsonNode json = ConfigLoader.mapper().readTree(dataDir.resolve("vacancies.json").toFile());
        var sorted = ConfigLoader.mapper().createArrayNode().add("email").add("telegram");
        assertEquals(sorted, json.get(0).get("notifiedChannels"));
        List<String> rows = Files.readString(dataDir.resolve("vacancies.csv")).lines().toList();
        assertTrue(rows.get(1).endsWith(";email, telegram"));
        assertTrue(rows.get(2).endsWith(";telegram"));
        assertTrue(rows.get(3).endsWith(";"));

        var viewed = store.markViewedWithResult(List.of(first.key()));
        assertEquals(Set.of("email", "telegram"), viewed.vacancies().getFirst().notifiedChannels());
        var merged = store.merge(List.of(first), T2);
        assertEquals(viewed.vacancies(), merged.vacancies());
        assertEquals(merged.vacancies(), new VacancyStore(dataDir).load());
    }

    @Test
    void markNotifiedWithEmptyUnknownOrAlreadyNotifiedKeysDoesNotRewriteFiles() throws IOException {
        Path dataDir = tempDir.resolve("notify-no-op");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        store.merge(List.of(v), T1);
        var before = store.markNotified(List.of(v.key()), "telegram").vacancies();
        Path jsonPath = dataDir.resolve("vacancies.json");
        Path csvPath = dataDir.resolve("vacancies.csv");
        FileTime oldTime = FileTime.from(T1);
        Files.setLastModifiedTime(jsonPath, oldTime);
        Files.setLastModifiedTime(csvPath, oldTime);
        FileTime jsonTime = Files.getLastModifiedTime(jsonPath);
        FileTime csvTime = Files.getLastModifiedTime(csvPath);

        for (List<String> keys : List.of(List.<String>of(), List.of("hh:missing"), List.of(v.key(), v.key()))) {
            var result = store.markNotified(keys, "telegram");

            assertEquals(0, result.markedCount());
            assertNull(result.csvWarning());
            assertEquals(before, result.vacancies());
            assertEquals(jsonTime, Files.getLastModifiedTime(jsonPath));
            assertEquals(csvTime, Files.getLastModifiedTime(csvPath));
        }
    }

    @Test
    void markNotifiedPersistsJsonWhenCsvTargetIsBlocked() throws IOException {
        Path dataDir = tempDir.resolve("notify-blocked-csv");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        store.merge(List.of(v), T1);
        Path csvPath = dataDir.resolve("vacancies.csv");
        Files.delete(csvPath);
        Files.createDirectory(csvPath);
        Files.writeString(csvPath.resolve("keep.txt"), "busy");

        var result = store.markNotified(List.of(v.key()), "telegram");

        assertEquals(1, result.markedCount());
        assertNotNull(result.csvWarning());
        assertEquals(List.of(new StoredVacancy(v, T1, T1, true, Set.of("telegram"))), result.vacancies());
        assertEquals(result.vacancies(), new VacancyStore(dataDir).load());
        assertEquals("busy", Files.readString(csvPath.resolve("keep.txt")));
    }

    @Test
    void concurrentMarkNotifiedFromDifferentInstancesKeepsBothChannels() throws Exception {
        Path dataDir = tempDir.resolve("notify-concurrent");
        VacancyStore first = new VacancyStore(dataDir);
        VacancyStore second = new VacancyStore(dataDir);
        Vacancy v = vacancy("hh", "1", "Java Developer", "Acme", PUBLISHED_1, "q1");
        first.merge(List.of(v), T1);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var email = pool.submit(() -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return first.markNotified(List.of(v.key()), "email");
            });
            var telegram = pool.submit(() -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return second.markNotified(List.of(v.key()), "telegram");
            });
            start.countDown();
            assertEquals(1, email.get(10, TimeUnit.SECONDS).markedCount());
            assertEquals(1, telegram.get(10, TimeUnit.SECONDS).markedCount());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }

        assertEquals(Set.of("email", "telegram"), first.load().getFirst().notifiedChannels());
    }

    @Test
    void writesJsonFieldsAndCsvWithBomAndSemanticFlags() throws Exception {
        Path dataDir = tempDir.resolve("data");
        VacancyStore store = new VacancyStore(dataDir, "backend", Map.of("backend", "Бэкенд", "java", "Java вакансии"));
        Vacancy v = vacancy("hh", "123", "Java Developer", "Acme", PUBLISHED_1, "q1");
        Instant now = Instant.parse("2026-01-02T03:04:05Z");

        store.merge(List.of(v), now);

        Path jsonPath = dataDir.resolve("vacancies.json");
        Path csvPath = dataDir.resolve("vacancies.csv");
        assertTrue(Files.isRegularFile(jsonPath));
        assertTrue(Files.isRegularFile(csvPath));

        JsonNode json = ConfigLoader.mapper().readTree(Files.readString(jsonPath, StandardCharsets.UTF_8));
        assertTrue(json.isArray());
        assertEquals(1, json.size());
        JsonNode item = json.get(0);
        assertEquals("hh:123", item.get("key").asText());
        assertEquals("hh", item.get("source").asText());
        assertEquals("java", item.get("category").asText());
        assertEquals("123", item.get("externalId").asText());
        assertEquals("Java Developer", item.get("title").asText());
        assertEquals("Acme", item.get("company").asText());
        assertEquals("100 000 RUB", item.get("salary").asText());
        assertEquals("Moscow", item.get("city").asText());
        assertEquals(PUBLISHED_1.toString(), item.get("publishedAt").asText());
        assertEquals("https://example.test/hh/123", item.get("url").asText());
        assertEquals("q1", item.get("query").asText());
        assertEquals("middle", item.get("level").asText());
        assertEquals("Java", item.get("skills").asText());
        assertEquals(now.toString(), item.get("firstSeenAt").asText());
        assertEquals(now.toString(), item.get("lastSeenAt").asText());
        assertTrue(item.get("isNew").asBoolean());
        assertEquals(ConfigLoader.mapper().createArrayNode(), item.get("notifiedChannels"));

        byte[] csvBytes = Files.readAllBytes(csvPath);
        assertTrue(csvBytes.length > 3);
        assertEquals((byte) 0xEF, csvBytes[0]);
        assertEquals((byte) 0xBB, csvBytes[1]);
        assertEquals((byte) 0xBF, csvBytes[2]);
        String csv = new String(csvBytes, 3, csvBytes.length - 3, StandardCharsets.UTF_8);
        List<String> lines = csv.lines().toList();
        assertEquals(2, lines.size());
        assertEquals("Источник;Категория;Новое;Название;Компания;Зарплата;Город;Дата публикации;Запрос;"
                + "Уровень;Ссылка;Впервые найдено;Последний раз найдено;Отправлено в", lines.get(0));
        String expectedRow = String.join(";", "hh", "Java вакансии", "Да", "Java Developer", "Acme",
                "100 000 RUB", "Moscow", PUBLISHED_1.toString(), "q1", "middle",
                "https://example.test/hh/123", now.toString(), now.toString(), "");
        assertEquals(expectedRow, lines.get(1));

        try (var files = Files.list(dataDir)) {
            List<String> names = files.map(path -> path.getFileName().toString()).sorted().toList();
            assertTrue(names.contains("vacancies.csv"), names.toString());
            assertTrue(names.contains("vacancies.json"), names.toString());
            assertFalse(names.stream().anyMatch(name -> name.endsWith(".tmp")), names.toString());
        }
    }

    @Test
    void loadsLegacyCategoriesAndPersistsMigrationOnNextWrite() throws IOException {
        Path dataDir = tempDir.resolve("legacy-categories");
        Files.createDirectories(dataDir);
        Path jsonPath = dataDir.resolve("vacancies.json");
        var mapper = ConfigLoader.mapper();
        var records = mapper.createArrayNode();
        records.add(mapper.readTree(recordJson("hh:1", "hh", "1")));
        records.add(((ObjectNode) mapper.readTree(recordJson("hh:2", "hh", "2")))
                .putNull("category").putNull("notifiedChannels"));
        records.add(((ObjectNode) mapper.readTree(recordJson("hh:3", "hh", "3"))).put("category", " \t"));
        records.add(((ObjectNode) mapper.readTree(recordJson("hh:4", "hh", "4"))).put("category", "retired"));
        String legacyJson = mapper.writeValueAsString(records);
        Files.writeString(jsonPath, legacyJson);
        VacancyStore store = new VacancyStore(dataDir, "backend", Map.of("backend", "Бэкенд", "qa", "QA"));

        List<StoredVacancy> loaded = store.load();

        List<String> expectedCategories = List.of("backend", "backend", "backend", "retired");
        assertEquals(expectedCategories, loaded.stream().map(item -> item.vacancy().category()).toList());
        assertTrue(loaded.stream().allMatch(item -> item.isNew() && T1.equals(item.firstSeenAt())
                && T1.equals(item.lastSeenAt()) && item.notifiedChannels().isEmpty()));
        assertEquals(legacyJson, Files.readString(jsonPath));

        Vacancy update = vacancy("hh", "1", "Updated", "Acme", PUBLISHED_2, "q1").withCategory("qa");
        var merged = store.merge(List.of(update), T2);

        assertTrue(merged.newlyFound().isEmpty());
        assertEquals("Updated", merged.vacancies().getFirst().vacancy().title());
        assertEquals(expectedCategories, merged.vacancies().stream().map(item -> item.vacancy().category()).toList());
        var reopened = new VacancyStore(dataDir, "qa", Map.of("qa", "QA"));
        assertEquals(merged.vacancies(), reopened.load());
        String csv = Files.readString(dataDir.resolve("vacancies.csv"));
        assertTrue(csv.contains("hh;Бэкенд;Да;Updated;"));
        assertTrue(csv.contains("hh;retired;Да;Java Developer;"));
    }

    @Test
    void mergeAssignsConfiguredDefaultToNewVacanciesWithoutCategory() throws IOException {
        var store = new VacancyStore(tempDir.resolve("new-default"), "backend", Map.of("backend", "Бэкенд"));
        Vacancy uncategorized = new Vacancy("hh", "1", "Java Developer", null, null, null, null, null, null, null,
                null);
        Vacancy blank = vacancy("hh", "2", "QA Developer", "Acme", PUBLISHED_1, "q1").withCategory(" ");

        assertNull(uncategorized.category());
        assertEquals(List.of(uncategorized.withCategory("backend"), blank.withCategory("backend")),
                store.merge(List.of(uncategorized, blank), T1).newlyFound());
    }

    @Test
    void csvEscapesSeparatorsAndProtectsAgainstFormulas() throws IOException {
        Path dataDir = tempDir.resolve("csv");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v = new Vacancy("hh", "7", "=1+1", "A;B", "", "Moscow", null,
                "https://example.test/hh/7", "q", "-", "");

        store.merge(List.of(v), T1);

        String csv = Files.readString(dataDir.resolve("vacancies.csv"), StandardCharsets.UTF_8);
        assertTrue(csv.contains(";'=1+1;"), "формула должна быть экранирована апострофом");
        assertTrue(csv.contains("\"A;B\""), "значение с разделителем должно быть в кавычках");
    }

    @Test
    void loadRejectsCorruptJsonAsIOException() throws IOException {
        Path dataDir = tempDir.resolve("corrupt");
        Files.createDirectories(dataDir);
        VacancyStore store = new VacancyStore(dataDir);

        List<String> invalidJson = List.of("not json", "null", "[null]", "{}");
        for (String content : invalidJson) {
            Files.writeString(dataDir.resolve("vacancies.json"), content, StandardCharsets.UTF_8);
            assertThrows(IOException.class, store::load, content);
        }

        Files.writeString(dataDir.resolve("vacancies.json"), "[]", StandardCharsets.UTF_8);
        assertTrue(store.load().isEmpty());
    }

    @Test
    void persistedVacancyKeepsNullFieldsAfterReopen() throws IOException {
        Path dataDir = tempDir.resolve("nullable");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v = new Vacancy("hh", "9", "Java Developer", null, null, null, null, null, null, null, null);

        store.merge(List.of(v), T1);

        StoredVacancy loaded = new VacancyStore(dataDir).load().get(0);
        assertEquals(v.withCategory("java"), loaded.vacancy());
        assertNull(loaded.vacancy().company());
        assertNull(loaded.vacancy().publishedAt());
        assertNull(loaded.vacancy().query());
    }

    @Test
    void mergePreservesEmptyStringFieldsAfterReopenAndSeenTimestamps() throws IOException {
        Path dataDir = tempDir.resolve("empties");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy empty = new Vacancy("hh", "11", "Java Developer", "", "", "", null, "", "", "", "");

        store.merge(List.of(empty), T1);

        StoredVacancy loaded = new VacancyStore(dataDir).load().get(0);
        assertEquals(empty.withCategory("java"), loaded.vacancy());
        assertEquals("", loaded.vacancy().company());
        assertEquals("", loaded.vacancy().salary());
        assertEquals("", loaded.vacancy().city());
        assertEquals("", loaded.vacancy().url());
        assertEquals("", loaded.vacancy().query());
        assertEquals("", loaded.vacancy().level());
        assertEquals("", loaded.vacancy().skills());
        assertEquals(T1, loaded.firstSeenAt());
        assertEquals(T1, loaded.lastSeenAt());
        assertTrue(loaded.isNew());

        VacancyStore.MergeResult second = store.merge(List.of(empty), T2);
        StoredVacancy updated = second.vacancies().get(0);
        assertEquals(empty.withCategory("java"), updated.vacancy());
        assertEquals(T1, updated.firstSeenAt());
        assertEquals(T2, updated.lastSeenAt());
        assertTrue(updated.isNew());
    }

    @Test
    void mergeKeepsExistingFilledFieldsWhenIncomingFieldsAreBlank() throws IOException {
        Path dataDir = tempDir.resolve("keep-filled");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy full = vacancy("hh", "12", "Java Developer", "Acme", PUBLISHED_1, "q1");
        store.merge(List.of(full), T1);

        Vacancy blankIncoming = new Vacancy("hh", "12", "", "", "", "", null, "", "", "", "");
        VacancyStore.MergeResult result = store.merge(List.of(blankIncoming), T2);

        StoredVacancy stored = result.vacancies().get(0);
        assertEquals(full, stored.vacancy());
        assertEquals(T1, stored.firstSeenAt());
        assertEquals(T2, stored.lastSeenAt());
        assertTrue(stored.isNew());
    }

    @Test
    void mergeDoesNotMoveLastSeenAtBackwards() throws IOException {
        Path dataDir = tempDir.resolve("timestamps");
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v = vacancy("hh", "13", "Java Developer", "Acme", PUBLISHED_1, "q1");
        store.merge(List.of(v), T2);

        VacancyStore.MergeResult result = store.merge(List.of(v), T1);

        StoredVacancy stored = result.vacancies().get(0);
        assertEquals(T2, stored.firstSeenAt());
        assertEquals(T2, stored.lastSeenAt());
    }

    @Test
    void mergeStillCommitsJsonAndReturnsCsvWarningWhenCsvTargetIsBlocked() throws IOException {
        Path dataDir = tempDir.resolve("blocked-csv");
        Path csvAsDirectory = dataDir.resolve("vacancies.csv");
        Files.createDirectories(csvAsDirectory);
        Files.writeString(csvAsDirectory.resolve("keep.txt"), "busy", StandardCharsets.UTF_8);
        VacancyStore store = new VacancyStore(dataDir);
        Vacancy v = vacancy("hh", "14", "Java Developer", "Acme", PUBLISHED_1, "q1");

        VacancyStore.MergeResult result = store.merge(List.of(v), T1);

        assertNotNull(result.csvWarning());
        assertFalse(result.csvWarning().isBlank());
        assertEquals(List.of(v), result.newlyFound());
        assertEquals(1, result.vacancies().size());
        assertEquals(List.of(v), result.vacancies().stream().map(StoredVacancy::vacancy).toList());
        assertTrue(Files.isRegularFile(dataDir.resolve("vacancies.json")));
        assertTrue(Files.isDirectory(csvAsDirectory));
        assertEquals(result.vacancies(), new VacancyStore(dataDir).load());
        try (var files = Files.list(dataDir)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void concurrentMergeFromDifferentInstancesKeepsAllVacancies() throws Exception {
        Path dataDir = tempDir.resolve("concurrent");
        VacancyStore first = new VacancyStore(dataDir);
        VacancyStore second = new VacancyStore(dataDir);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<VacancyStore.MergeResult> firstTask = pool.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                VacancyStore.MergeResult last = null;
                for (int i = 1; i <= 10; i++) {
                    last = first.merge(List.of(vacancy("hh", String.valueOf(i), "Java " + i, "Acme",
                            PUBLISHED_1, "q1")), T1);
                }
                return last;
            });
            Future<VacancyStore.MergeResult> secondTask = pool.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                VacancyStore.MergeResult last = null;
                for (int i = 11; i <= 20; i++) {
                    last = second.merge(List.of(vacancy("habr", String.valueOf(i), "Java " + i, "Beta",
                            PUBLISHED_2, "q2")), T2);
                }
                return last;
            });
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            VacancyStore.MergeResult r1 = firstTask.get(30, TimeUnit.SECONDS);
            VacancyStore.MergeResult r2 = secondTask.get(30, TimeUnit.SECONDS);

            assertNull(r1.csvWarning());
            assertNull(r2.csvWarning());
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }

        List<StoredVacancy> loaded = new VacancyStore(dataDir).load();
        Set<String> keys = loaded.stream().map(stored -> stored.vacancy().key()).collect(Collectors.toSet());
        Set<String> expected = java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(i -> (i <= 10 ? "hh:" : "habr:") + i)
                .collect(Collectors.toSet());
        assertEquals(expected, keys);
        assertTrue(new String(Files.readAllBytes(dataDir.resolve("vacancies.csv")), StandardCharsets.UTF_8)
                .contains("hh;"));
    }

    @Test
    void loadRejectsBadRecordIdentityAndDuplicateKeysAsIOException() throws IOException {
        Path dataDir = tempDir.resolve("bad-records");
        Files.createDirectories(dataDir);
        VacancyStore store = new VacancyStore(dataDir);
        Path jsonPath = dataDir.resolve("vacancies.json");
        String valid = recordJson("hh:1", "hh", "1");

        List<String> invalid = List.of(
                "[" + recordJson("", "hh", "1") + "]",
                "[" + recordJson("   ", "hh", "1") + "]",
                "[" + recordJson(null, "hh", "1") + "]",
                "[" + recordJson("hh:1", "", "1") + "]",
                "[" + recordJson("hh:1", "   ", "1") + "]",
                "[" + recordJson("hh:1", null, "1") + "]",
                "[" + recordJson("hh:1", "hh", "") + "]",
                "[" + recordJson("hh:1", "hh", "   ") + "]",
                "[" + recordJson("hh:1", "hh", null) + "]",
                "[" + valid + "," + valid + "]",
                "[" + recordJson("hh:1", "hh", "1") + "," + recordJson("hh:1", "hh", "2") + "]"
        );
        for (String content : invalid) {
            Files.writeString(jsonPath, content, StandardCharsets.UTF_8);
            assertThrows(IOException.class, store::load, content);
            assertThrows(IOException.class, () -> store.markViewedWithResult(List.of()), content);
            assertThrows(IOException.class, () -> store.markNotified(List.of(), "email"), content);
            assertThrows(IOException.class,
                    () -> store.merge(List.of(vacancy("hh", "99", "Java", "Acme", PUBLISHED_1, "q")), T1), content);
        }

        Files.writeString(jsonPath, "[" + valid + "]", StandardCharsets.UTF_8);
        assertEquals(1, store.load().size());
    }

    @Test
    void loadRejectsKeyNotMatchingSourceAndExternalId() throws IOException {
        Path dataDir = tempDir.resolve("bad-key");
        Files.createDirectories(dataDir);
        VacancyStore store = new VacancyStore(dataDir);
        Files.writeString(dataDir.resolve("vacancies.json"),
                "[" + recordJson("hh:2", "hh", "1") + "]", StandardCharsets.UTF_8);

        IOException error = assertThrows(IOException.class, store::load);
        assertNotNull(error.getMessage());
    }

    private static String recordJson(String key, String source, String externalId) {
        return "{\"key\":" + quote(key)
                + ",\"source\":" + quote(source)
                + ",\"externalId\":" + quote(externalId)
                + ",\"title\":\"Java Developer\",\"firstSeenAt\":\"2026-01-01T10:00:00Z\","
                + "\"lastSeenAt\":\"2026-01-01T10:00:00Z\",\"isNew\":true}";
    }

    private static String quote(String value) {
        return value == null ? "null" : "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
