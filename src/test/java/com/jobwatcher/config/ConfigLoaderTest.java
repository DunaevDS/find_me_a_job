package com.jobwatcher.config;

import com.jobwatcher.core.VacancyFilter;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigLoaderTest {
    @TempDir
    Path tempDir;

    @Test
    void loadMissingFileCreatesSampleAndThrowsHelpfulException() throws Exception {
        Path config = tempDir.resolve("nested/dir/config.json");
        assertFalse(Files.exists(config));

        IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config));

        assertTrue(Files.isRegularFile(config), "должен быть создан пример конфига");
        assertTrue(Files.size(config) > 0, "пример конфига не должен быть пустым");
        String message = error.getMessage();
        assertNotNull(message);
        String absolute = config.toAbsolutePath().normalize().toString();
        assertTrue(message.contains(absolute), "сообщение должно содержать путь к созданному файлу");
        assertTrue(message.length() > absolute.length() + 10, "сообщение должно содержать подсказку");
        assertTrue(message.contains("«Обновить список»"));

        AppConfig loaded = ConfigLoader.load(config);
        assertEquals(Duration.ofHours(12), loaded.interval());
        assertTrue(loaded.runOnStart());
        assertTrue(loaded.queries().isEmpty());
        assertFalse(loaded.categories().isEmpty());
        assertTrue(loaded.categories().stream().allMatch(category -> !category.queries().isEmpty()));
        assertEquals(config.getParent().resolve("data").normalize(), loaded.dataDir());
    }

    @Test
    void loadParsesFullConfigAndResolvesRelativeDataDir() throws IOException {
        Path config = tempDir.resolve("config.json");
        Files.writeString(config, """
                {
                  "interval": "30m",
                  "intervalMinutes": 5,
                  "runOnStart": false,
                  "queries": [{"text": "java", "expandLevels": false}],
                  "levelWords": ["junior", "middle"],
                  "sites": [
                    {"type": "HH", "enabled": true, "url": "https://hh.ru/", "area": "Moscow", "areaId": 1, "maxPages": 3},
                    {"type": "habr", "enabled": false, "url": "ftp://ignored", "maxPages": 1}
                  ],
                  "filters": {"includeKeywords": ["java"], "excludeKeywords": ["intern"], "excludeCompanies": ["Bad"]},
                  "notifications": {"windowsToast": false},
                  "userAgent": "TestAgent/1.0",
                  "storage": {"dataDir": "custom-data"}
                }
                """, StandardCharsets.UTF_8);

        AppConfig config1 = ConfigLoader.load(config);

        assertEquals(Duration.ofMinutes(30), config1.interval());
        assertFalse(config1.runOnStart());
        assertEquals(List.of(new AppConfig.Query("java", false)), config1.queries());
        assertEquals(List.of("junior", "middle"), config1.levelWords());
        assertEquals(2, config1.sites().size());

        AppConfig.Site hh = config1.sites().get(0);
        assertEquals("hh", hh.type());
        assertTrue(hh.enabled());
        assertEquals("https://hh.ru/", hh.url());
        assertEquals("Moscow", hh.area());
        assertEquals(Integer.valueOf(1), hh.areaId());
        assertEquals(3, hh.maxPages());

        AppConfig.Site habr = config1.sites().get(1);
        assertEquals("habr", habr.type());
        assertFalse(habr.enabled());
        assertEquals("ftp://ignored", habr.url());
        assertNull(habr.area());
        assertNull(habr.areaId());
        assertEquals(1, habr.maxPages());

        assertEquals(List.of("java"), config1.filters().includeKeywords());
        assertEquals(List.of("intern"), config1.filters().excludeKeywords());
        assertEquals(List.of("Bad"), config1.filters().excludeCompanies());
        assertFalse(config1.windowsToast());
        assertEquals("TestAgent/1.0", config1.userAgent());
        assertEquals(tempDir.resolve("custom-data").toAbsolutePath().normalize(), config1.dataDir());
    }

    @Test
    void loadAppliesDefaultsForOptionalSections() throws IOException {
        Path config = tempDir.resolve("minimal.json");
        Files.writeString(config, "{\"queries\":[{\"text\":\"java\",\"expandLevels\":true}]}", StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(Duration.ofHours(12), loaded.interval());
        assertTrue(loaded.runOnStart());
        assertEquals(List.of(new AppConfig.Query("java", true)), loaded.queries());
        assertFalse(loaded.levelWords().isEmpty());
        assertTrue(loaded.sites().isEmpty());
        assertTrue(loaded.filters().includeKeywords().isEmpty());
        assertTrue(loaded.filters().excludeKeywords().isEmpty());
        assertTrue(loaded.filters().excludeCompanies().isEmpty());
        assertTrue(loaded.windowsToast());
        assertNotNull(loaded.userAgent());
        assertFalse(loaded.userAgent().isBlank());
        assertEquals(tempDir.resolve("data").toAbsolutePath().normalize(), loaded.dataDir());
    }

    @Test
    void loadKeepsExplicitEmptyLevelWordsAndDisabledSiteWithoutUrl() throws IOException {
        Path config = tempDir.resolve("explicit.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "levelWords": [],
                  "sites": [{"type": "HH", "enabled": false, "maxPages": 1}],
                  "notifications": {}
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertTrue(loaded.levelWords().isEmpty());
        assertTrue(loaded.queries().isEmpty());
        assertEquals(1, loaded.sites().size());
        AppConfig.Site site = loaded.sites().get(0);
        assertEquals("hh", site.type());
        assertFalse(site.enabled());
        assertNull(site.url());
        assertEquals(1, site.maxPages());
        assertTrue(loaded.windowsToast());
        assertTrue(loaded.runOnStart());
    }

    @Test
    void loadRejectsInvalidConfigAsIOException() throws Exception {
        Path config = tempDir.resolve("bad.json");
        List<String> invalidConfigs = List.of(
                "{",
                "null",
                "[]",
                "{\"queries\":[{\"text\":\"   \",\"expandLevels\":true}]}",
                "{\"interval\":\"soon\"}",
                "{\"queries\":[],\"sites\":[{\"type\":\"hh\",\"url\":\"ftp://hh.ru\"}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\" \"}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"hh\",\"url\":\"https://hh.ru/\",\"maxPages\":0}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"hh\",\"url\":\"https://hh.ru/\",\"maxPages\":-1}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"hh\",\"url\":\"https://hh.ru/\",\"maxPages\":51}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"habr\",\"url\":\"https://career.habr.com/\",\"maxPages\":51}]}",
                "{\"sites\":[{\"type\":\"hirehi\"}]}",
                "{\"sites\":[{\"type\":\"dreamjob\",\"url\":\"ftp://dreamjob.ru\"}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"hh\",\"url\":\"https://hh.ru/\",\"areaId\":0}]}",
                "{\"queries\":[],\"filters\":{\"includeKeywords\":[\"java\",null]}}",
                "{\"queries\":[]} trailing"
        );
        for (String json : invalidConfigs) {
            Files.writeString(config, json, StandardCharsets.UTF_8);
            IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config), json);
            assertNotNull(error.getMessage(), json);
        }
    }

    @Test
    void loadAcceptsMaxPagesBoundariesOneAndFifty() throws IOException {
        Path config = tempDir.resolve("pages.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "sites": [
                    {"type": "hh", "enabled": true, "url": "https://hh.ru/", "maxPages": 1},
                    {"type": "habr", "enabled": true, "url": "https://career.habr.com/", "maxPages": 50}
                  ]
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(1, loaded.sites().get(0).maxPages());
        assertEquals(50, loaded.sites().get(1).maxPages());
    }

    @Test
    void loadRejectsMaxPagesOutsideOneToFiftyIncludingDisabledSites() throws IOException {
        Path config = tempDir.resolve("bad-pages.json");
        for (int pages : List.of(-5, 0, 51, 100)) {
            String json = """
                    {"queries": [], "sites": [
                      {"type": "hh", "enabled": true, "url": "https://hh.ru/", "maxPages": %d}
                    ]}
                    """.formatted(pages);
            Files.writeString(config, json, StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> ConfigLoader.load(config), json);

            String disabledJson = """
                    {"queries": [], "sites": [
                      {"type": "hh", "enabled": false, "url": "https://hh.ru/", "maxPages": %d}
                    ]}
                    """.formatted(pages);
            Files.writeString(config, disabledJson, StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> ConfigLoader.load(config), disabledJson);
        }
    }

    @Test
    void defaultsExcludeTestingVacanciesByTitle() throws Exception {
        AppConfig defaults = loadLegacyDefaultJson();

        AppConfig.Category java = defaults.categories().stream()
                .filter(category -> category.id().equals("java")).findFirst().orElseThrow();
        List<String> exclude = java.excludeKeywords();
        assertTrue(exclude.containsAll(List.of("qa", "aqa", "qaa", "sdet",
                "тестировщик", "тестирование", "тестированию")), exclude.toString());
        assertFalse(VacancyFilter.matches(
                new Vacancy("hh", "1", "Инженер по автоматизированному тестированию (Java)", "Acme",
                        "100 000 RUB", "Тюмень", null, "https://hh.ru/vacancy/1", "middle java",
                        "middle", ""),
                java, defaults.filters().excludeCompanies()));
        assertTrue(VacancyFilter.matches(
                new Vacancy("hh", "2", "Java-разработчик", "Acme",
                        "100 000 RUB", "Тюмень", null, "https://hh.ru/vacancy/2", "middle java",
                        "middle", ""),
                java, defaults.filters().excludeCompanies()));
    }

    @Test
    void defaultsContainJavaAndSupportCategoriesWithLegacyCompatibleFilters() throws Exception {
        AppConfig defaults = loadLegacyDefaultJson();

        assertEquals(List.of("java", "support"),
                defaults.categories().stream().map(AppConfig.Category::id).toList());
        assertEquals(List.of("java", "support"), List.copyOf(defaults.categoryLabels().keySet()));
        assertTrue(defaults.categoryLabels().values().stream().noneMatch(String::isBlank));

        AppConfig.Category support = defaults.categories().get(1);
        assertEquals("support", support.id());
        assertTrue(support.includeKeywords().contains("*support*"));
        assertTrue(support.excludeKeywords().containsAll(List.of("l1", "l2", "junior", "intern")));
        assertFalse(support.queries().isEmpty());
        assertTrue(support.queries().stream().anyMatch(query -> "L3 support engineer".equals(query.text())));

        assertTrue(defaults.filters().excludeCompanies().isEmpty());
    }

    @Test
    void loadParsesCategoriesAndIgnoresLegacyQueriesWhenCategoriesPresent() throws IOException {
        Path config = tempDir.resolve("categories.json");
        Files.writeString(config, """
                {
                  "queries": [{"text": "legacy", "expandLevels": true}],
                  "categories": [
                    {"id": "java", "label": "Java-разработчик",
                     "queries": [{"text": "middle java", "expandLevels": true}],
                     "includeKeywords": ["java", "jvm"],
                     "excludeKeywords": ["intern"]},
                    {"id": "support", "queries": [{"text": "L3 support", "expandLevels": false}],
                     "includeKeywords": ["*support*"]},
                    {"id": "ops", "label": "  Оператор  ",
                     "queries": [{"text": "operator", "expandLevels": false}],
                     "includeKeywords": [], "excludeKeywords": []}
                  ],
                  "filters": {"excludeCompanies": ["Bad"]}
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertTrue(loaded.queries().isEmpty());
        assertEquals(3, loaded.categories().size());

        AppConfig.Category java = loaded.categories().get(0);
        assertEquals("java", java.id());
        assertEquals("Java-разработчик", java.label());
        assertEquals(List.of(new AppConfig.Query("middle java", true)), java.queries());
        assertEquals(List.of("java", "jvm"), java.includeKeywords());
        assertEquals(List.of("intern"), java.excludeKeywords());

        AppConfig.Category support = loaded.categories().get(1);
        assertEquals("support", support.id());
        assertEquals("support", support.label());
        assertEquals(List.of(new AppConfig.Query("L3 support", false)), support.queries());
        assertEquals(List.of("*support*"), support.includeKeywords());
        assertTrue(support.excludeKeywords().isEmpty());

        AppConfig.Category ops = loaded.categories().get(2);
        assertEquals("ops", ops.id());
        assertEquals("Оператор", ops.label());
        assertTrue(ops.includeKeywords().isEmpty());

        var labels = loaded.categoryLabels();
        assertEquals("Java-разработчик", labels.get("java"));
        assertEquals("support", labels.get("support"));
        assertEquals("Оператор", labels.get("ops"));
        assertEquals(List.of("java", "support", "ops"), List.copyOf(labels.keySet()));
        assertThrows(UnsupportedOperationException.class, () -> labels.put("new", "New"));
        assertEquals(List.of("Bad"), loaded.filters().excludeCompanies());
    }

    @Test
    void loadCreatesDefaultJavaCategoryFromLegacyFilters() throws IOException {
        Path config = tempDir.resolve("legacy.json");
        Files.writeString(config, """
                {
                  "queries": [{"text": "java", "expandLevels": false}],
                  "filters": {"includeKeywords": ["java"], "excludeKeywords": ["intern"],
                              "excludeCompanies": ["Bad"]}
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(List.of(new AppConfig.Query("java", false)), loaded.queries());
        assertEquals(1, loaded.categories().size());
        AppConfig.Category category = loaded.categories().get(0);
        assertEquals("java", category.id());
        assertEquals("Java", category.label());
        assertEquals(List.of(new AppConfig.Query("java", false)), category.queries());
        assertEquals(List.of("java"), category.includeKeywords());
        assertEquals(List.of("intern"), category.excludeKeywords());
        assertEquals(java.util.Map.of("java", "Java"), loaded.categoryLabels());
    }

    @Test
    void loadRejectsInvalidCategories() throws IOException {
        Path config = tempDir.resolve("bad-categories.json");
        List<String> invalidConfigs = List.of(
                "{\"categories\":[{\"id\":\"bad-id\",\"queries\":[{\"text\":\"q\"}]}]}",
                "{\"categories\":[{\"id\":\"java_1\",\"queries\":[{\"text\":\"q\"}]}]}",
                "{\"categories\":[{\"id\":\"джава\",\"queries\":[{\"text\":\"q\"}]}]}",
                "{\"categories\":[{\"queries\":[{\"text\":\"q\"}]}]}",
                "{\"categories\":[{\"id\":\"   \",\"queries\":[{\"text\":\"q\"}]}]}",
                "{\"categories\":[{\"id\":\"java\",\"queries\":[{\"text\":\"q\"}]},"
                        + "{\"id\":\"java\",\"queries\":[{\"text\":\"q2\"}]}]}",
                "{\"categories\":[{\"id\":\"java\",\"queries\":[]}]}",
                "{\"categories\":[{\"id\":\"java\"}]}",
                "{\"categories\":[{\"id\":\"java\",\"queries\":[{\"text\":\"   \"}]}]}",
                "{\"categories\":[{\"id\":\"java\",\"queries\":[null]}]}",
                "{\"categories\":[{\"id\":\"java\",\"queries\":[{\"text\":\"q\"}],"
                        + "\"includeKeywords\":[\"java\",null]}]}",
                "{\"categories\":[null]}"
        );
        for (String json : invalidConfigs) {
            Files.writeString(config, json, StandardCharsets.UTF_8);
            IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config), json);
            assertNotNull(error.getMessage(), json);
            assertTrue(error.getMessage().contains("Некорректный конфиг"), json);
        }
    }

    @Test
    void loadAcceptsCategoriesWithBoundaryIdsAndMultipleCategories() throws IOException {
        Path config = tempDir.resolve("category-boundaries.json");
        Files.writeString(config, """
                {
                  "categories": [
                    {"id": "A1", "queries": [{"text": "q", "expandLevels": false}]},
                    {"id": "0", "label": "Zero", "queries": [{"text": "z", "expandLevels": false}]}
                  ]
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(2, loaded.categories().size());
        assertEquals("A1", loaded.categories().get(0).id());
        assertEquals("0", loaded.categories().get(1).id());
        assertEquals("Zero", loaded.categories().get(1).label());
    }

    @Test
    void loadParsesRegionCityAndTimeoutSecondsForNewSites() throws IOException {
        Path config = tempDir.resolve("new-sites.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "sites": [
                    {"type": "trudvsem", "enabled": true, "url": "https://trudvsem.ru/",
                     "region": " 7200000000000 ", "maxPages": 1, "timeoutSeconds": 90},
                    {"type": "superjob", "enabled": true, "url": "https://tyumen.superjob.ru/",
                     "city": " Тюмень ", "maxPages": 2},
                    {"type": "zarplata", "enabled": true, "url": "https://tyumen.zarplata.ru/"},
                    {"type": "gorodrabot", "enabled": true, "url": "https://tumen.gorodrabot.ru/"},
                    {"type": "avito", "enabled": false, "url": "https://www.avito.ru/tyumen/vakansii"}
                  ]
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(5, loaded.sites().size());

        AppConfig.Site trudvsem = loaded.sites().get(0);
        assertEquals("trudvsem", trudvsem.type());
        assertEquals("https://trudvsem.ru/", trudvsem.url());
        assertEquals("7200000000000", trudvsem.region());
        assertNull(trudvsem.city());
        assertEquals(Integer.valueOf(90), trudvsem.timeoutSeconds());
        assertEquals(1, trudvsem.maxPages());

        AppConfig.Site superjob = loaded.sites().get(1);
        assertEquals("superjob", superjob.type());
        assertEquals("Тюмень", superjob.city());
        assertNull(superjob.region());
        assertNull(superjob.timeoutSeconds());
        assertEquals(2, superjob.maxPages());

        AppConfig.Site zarplata = loaded.sites().get(2);
        assertEquals("zarplata", zarplata.type());
        assertEquals("https://tyumen.zarplata.ru/", zarplata.url());
        assertNull(zarplata.region());
        assertNull(zarplata.city());
        assertNull(zarplata.timeoutSeconds());

        AppConfig.Site gorodrabot = loaded.sites().get(3);
        assertEquals("gorodrabot", gorodrabot.type());
        assertEquals("https://tumen.gorodrabot.ru/", gorodrabot.url());
        assertNull(gorodrabot.timeoutSeconds());

        AppConfig.Site avito = loaded.sites().get(4);
        assertEquals("avito", avito.type());
        assertFalse(avito.enabled());
    }

    @Test
    void loadAcceptsTrudvsemWithoutRegionAndParsesLinkedinLocation() throws IOException {
        Path config = tempDir.resolve("global-trudvsem.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "sites": [
                    {"type": "trudvsem", "enabled": true, "url": "https://trudvsem.ru/"},
                    {"type": "trudvsem", "enabled": true, "url": "https://trudvsem.ru/", "region": "   "},
                    {"type": "linkedin", "enabled": true, "url": "https://www.linkedin.com/",
                     "location": "  Россия  ", "maxPages": 1},
                    {"type": "linkedin", "enabled": false, "url": "https://www.linkedin.com/"}
                  ]
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(4, loaded.sites().size());
        AppConfig.Site missingRegion = loaded.sites().get(0);
        assertEquals("trudvsem", missingRegion.type());
        assertTrue(missingRegion.enabled());
        assertNull(missingRegion.region());

        AppConfig.Site blankRegion = loaded.sites().get(1);
        assertEquals("", blankRegion.region());

        AppConfig.Site linkedin = loaded.sites().get(2);
        assertEquals("linkedin", linkedin.type());
        assertTrue(linkedin.enabled());
        assertEquals("Россия", linkedin.location());
        assertEquals(1, linkedin.maxPages());

        AppConfig.Site disabledLinkedin = loaded.sites().get(3);
        assertFalse(disabledLinkedin.enabled());
        assertNull(disabledLinkedin.location());
    }

    @Test
    void loadAcceptsTimeoutSecondsBoundariesFiveAndThreeHundred() throws IOException {
        Path config = tempDir.resolve("timeouts.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "sites": [
                    {"type": "trudvsem", "enabled": true, "url": "https://trudvsem.ru/",
                     "region": "7200000000000", "timeoutSeconds": 5},
                    {"type": "trudvsem", "enabled": false, "url": "https://trudvsem.ru/",
                     "timeoutSeconds": 300}
                  ]
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(Integer.valueOf(5), loaded.sites().get(0).timeoutSeconds());
        assertEquals(Integer.valueOf(300), loaded.sites().get(1).timeoutSeconds());
    }

    @Test
    void loadRejectsInvalidNewSiteFields() throws IOException {
        Path config = tempDir.resolve("bad-new-sites.json");
        List<String> invalidConfigs = List.of(
                "{\"queries\":[],\"sites\":[{\"type\":\"trudvsem\",\"enabled\":true,\"url\":\"https://trudvsem.ru/\",\"region\":\"7200000000000\",\"timeoutSeconds\":4}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"trudvsem\",\"enabled\":true,\"url\":\"https://trudvsem.ru/\",\"region\":\"7200000000000\",\"timeoutSeconds\":301}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"trudvsem\",\"enabled\":true,\"url\":\"https://trudvsem.ru/\",\"region\":\"7200000000000\",\"timeoutSeconds\":0}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"trudvsem\",\"enabled\":true,\"url\":\"https://trudvsem.ru/\",\"region\":\"7200000000000\",\"timeoutSeconds\":-10}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"zarplata\",\"enabled\":true}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"zarplata\",\"enabled\":true,\"url\":\"ftp://tyumen.zarplata.ru/\"}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"superjob\",\"enabled\":true,\"url\":\"tyumen.superjob.ru\"}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"gorodrabot\",\"enabled\":true,\"url\":\"\"}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"zarplata\",\"enabled\":true,\"url\":\"https://tyumen.zarplata.ru/\",\"timeoutSeconds\":301}]}",
                "{\"queries\":[],\"sites\":[{\"type\":\"linkedin\",\"enabled\":true,\"url\":\"ftp://www.linkedin.com/\"}]}"
        );
        for (String json : invalidConfigs) {
            Files.writeString(config, json, StandardCharsets.UTF_8);
            IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config), json);
            assertNotNull(error.getMessage(), json);
        }
    }

    @Test
    void defaultsHaveNoCategoriesAndUseGenericSites() throws IOException {
        AppConfig defaults = ConfigLoader.defaults(tempDir.resolve("config.yaml"));

        assertTrue(defaults.categories().isEmpty());
        assertTrue(defaults.queries().isEmpty());
        assertTrue(defaults.levelWords().isEmpty());
        assertTrue(defaults.loadWarnings().stream()
                .anyMatch(warning -> warning.toLowerCase(java.util.Locale.ROOT).contains("категор")),
                defaults.loadWarnings().toString());

        AppConfig.Site trudvsem = defaults.sites().stream()
                .filter(site -> site.type().equals("trudvsem")).findFirst().orElseThrow();
        assertTrue(trudvsem.enabled());
        assertEquals("https://trudvsem.ru/", trudvsem.url());
        assertNull(trudvsem.region());
        assertEquals(Integer.valueOf(90), trudvsem.timeoutSeconds());
        assertEquals(1, trudvsem.maxPages());

        AppConfig.Site superjob = defaults.sites().stream()
                .filter(site -> site.type().equals("superjob")).findFirst().orElseThrow();
        assertTrue(superjob.enabled());
        assertEquals("https://www.superjob.ru/", superjob.url());
        assertNull(superjob.city());

        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("hh") && site.enabled()
                && site.url().equals("https://hh.ru/")));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("habr") && site.enabled()
                && site.url().equals("https://career.habr.com")));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("zarplata") && site.enabled()
                && site.url().equals("https://www.zarplata.ru/")));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("gorodrabot") && site.enabled()
                && site.url().equals("https://gorodrabot.ru/")));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("avito") && !site.enabled()
                && site.url().equals("https://www.avito.ru/vakansii")));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("hirehi") && site.enabled()
                && site.url().equals("https://hirehi.ru/") && site.maxPages() == 2));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("dreamjob") && site.enabled()
                && site.url().equals("https://dreamjob.ru/") && site.maxPages() == 1));
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("linkedin") && !site.enabled()
                && site.url().equals("https://www.linkedin.com/") && site.location().isEmpty()
                && site.maxPages() == 1));

        assertTrue(defaults.sites().stream().allMatch(site -> site.area() == null && site.areaId() == null
                && site.region() == null && site.city() == null), "общие defaults не должны содержать городские параметры");
    }

    @Test
    void loadParsesHttpPollingUiAndNotificationSettings() throws IOException {
        Path config = tempDir.resolve("settings.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "http": {
                    "defaultTimeoutSeconds": 30,
                    "browserUserAgent": "CustomAgent/2.0",
                    "retries": 3,
                    "retryDelayMs": 1500,
                    "maxResponseBytes": 1048576,
                    "hhApiPauseSeconds": 10
                  },
                  "polling": {"concurrency": 6, "maxPerHost": 3},
                  "ui": {
                    "intervalOptionsMinutes": [60, 15, 60, 30],
                    "logMaxLines": 500,
                    "windowWidth": 1400,
                    "windowHeight": 900
                  },
                  "notifications": {
                    "windowsToast": false,
                    "toastTimeoutSeconds": 12,
                    "maxToastTitles": 5,
                    "toastMaxLength": 120
                  }
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(new AppConfig.HttpSettings(30, "CustomAgent/2.0", 3, 1500, 1048576, 10), loaded.http());
        assertEquals(new AppConfig.PollingSettings(6, 3), loaded.polling());
        assertEquals(List.of(60, 15, 30), loaded.ui().intervalOptionsMinutes());
        assertEquals(List.of("60m", "15m", "30m"), loaded.ui().intervalPresets());
        assertEquals(500, loaded.ui().logMaxLines());
        assertEquals(1400, loaded.ui().windowWidth());
        assertEquals(900, loaded.ui().windowHeight());
        assertEquals(new AppConfig.NotificationSettings(false, 12, 5, 120), loaded.notifications());
        assertFalse(loaded.windowsToast());
    }

    @Test
    void loadAppliesDefaultsForNewSettingsSections() throws IOException {
        Path config = tempDir.resolve("defaults-new-settings.json");
        Files.writeString(config, "{\"queries\":[]}", StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(AppConfig.HttpSettings.defaults(), loaded.http());
        assertEquals(20, loaded.http().defaultTimeoutSeconds());
        assertEquals(0, loaded.http().retries());
        assertEquals(500, loaded.http().retryDelayMs());
        assertEquals(20 * 1024 * 1024, loaded.http().maxResponseBytes());
        assertEquals(600, loaded.http().hhApiPauseSeconds());
        assertEquals(new AppConfig.PollingSettings(8, 2), loaded.polling());
        assertEquals(AppConfig.UiSettings.defaults(), loaded.ui());
        assertEquals(200, loaded.ui().logMaxLines());
        assertEquals(1200, loaded.ui().windowWidth());
        assertEquals(750, loaded.ui().windowHeight());
        assertEquals(new AppConfig.NotificationSettings(true, 8, 3, 200), loaded.notifications());
        assertTrue(loaded.windowsToast());
    }

    @Test
    void loadAppliesDefaultsForEmptyNewSettingsObjects() throws IOException {
        Path config = tempDir.resolve("empty-sections.json");
        Files.writeString(config, """
                {"queries": [], "http": {}, "polling": {}, "ui": {}, "notifications": {}}
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(AppConfig.HttpSettings.defaults(), loaded.http());
        assertEquals(new AppConfig.PollingSettings(8, 2), loaded.polling());
        assertEquals(AppConfig.UiSettings.defaults(), loaded.ui());
        assertEquals(new AppConfig.NotificationSettings(true, 8, 3, 200), loaded.notifications());
    }

    @Test
    void defaultsPopulateNewSettingsWithExpectedDefaults() throws IOException {
        AppConfig defaults = ConfigLoader.defaults(tempDir.resolve("config.json"));

        assertEquals(AppConfig.HttpSettings.defaults(), defaults.http());
        assertEquals(new AppConfig.PollingSettings(8, 2), defaults.polling());
        assertEquals(AppConfig.UiSettings.defaults(), defaults.ui());
        assertEquals(List.of("1h", "2h", "3h", "6h", "12h", "24h"), defaults.ui().intervalPresets());
        assertEquals(new AppConfig.NotificationSettings(true, 8, 3, 200), defaults.notifications());
        assertTrue(defaults.windowsToast());
        var delivery = defaults.notifications().delivery();
        assertEquals(20, delivery.batchSize());
        assertEquals(15, delivery.telegram().timeoutSeconds());
        assertEquals("https://api.telegram.org", delivery.telegram().apiBase());
        assertEquals(20, delivery.email().timeoutSeconds());
        assertEquals(465, delivery.email().smtpPort());
        assertEquals("SSL", delivery.email().security());
        assertTrue(delivery.channelLabels().isEmpty());
        assertTrue(delivery.warnings().isEmpty());
    }

    @Test
    void loadMergesPollingSettingsAndDefaultsMissingFieldsIndependently() throws IOException {
        Path config = tempDir.resolve("config.yaml");
        Files.writeString(config, "polling:\n  maxPerHost: 4\n", StandardCharsets.UTF_8);
        assertEquals(new AppConfig.PollingSettings(8, 4), ConfigLoader.load(config).polling());

        Files.writeString(tempDir.resolve("config.local.yaml"), "polling:\n  concurrency: 6\n", StandardCharsets.UTF_8);
        assertEquals(new AppConfig.PollingSettings(6, 4), ConfigLoader.load(config).polling());
    }

    @Test
    void loadMergesSiteMaxParallelAndAllowsExplicitNullToResetIt() throws IOException {
        Path config = tempDir.resolve("config.yaml");
        Path local = tempDir.resolve("config.local.yaml");
        Files.writeString(config, """
                sites:
                  - {type: hh, url: 'https://hh.ru/', maxParallel: 1}
                  - {type: habr, url: 'https://career.habr.com/', maxParallel: 16}
                  - {type: hirehi, url: 'https://hirehi.ru/', maxParallel: 5}
                  - {type: dreamjob, url: 'https://dreamjob.ru/'}
                """, StandardCharsets.UTF_8);

        var base = ConfigLoader.load(config);
        assertEquals(1, base.sites().get(0).maxParallel());
        assertEquals(16, base.sites().get(1).maxParallel());
        assertEquals(5, base.sites().get(2).maxParallel());
        assertNull(base.sites().get(3).maxParallel());

        Files.writeString(local, """
                sites:
                  - {type: HH, maxPages: 3}
                  - {type: habr, maxParallel: 5}
                  - {type: hirehi, maxParallel: null}
                """, StandardCharsets.UTF_8);
        var merged = ConfigLoader.load(config);
        assertEquals(1, merged.sites().get(0).maxParallel());
        assertEquals(3, merged.sites().get(0).maxPages());
        assertEquals(5, merged.sites().get(1).maxParallel());
        assertEquals("https://career.habr.com/", merged.sites().get(1).url());
        assertNull(merged.sites().get(2).maxParallel());
        assertNull(merged.sites().get(3).maxParallel());
        assertEquals(new AppConfig.PollingSettings(8, 2), merged.polling());
    }

    @Test
    void loadRejectsInvalidSiteMaxParallelEvenWhenDisabled() throws IOException {
        Path config = tempDir.resolve("config.yaml");
        for (String invalid : List.of("-1", "0", "17", "1.5", "true", "invalid")) {
            Files.writeString(config, "sites: [{type: hh, enabled: false, maxParallel: " + invalid + "}]",
                    StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> ConfigLoader.load(config), invalid);
        }
    }

    @Test
    void siteKeepsLegacyConstructorAndValidatesDirectMaxParallel() {
        assertNull(new AppConfig.Site("hh", true, "https://hh.ru/", null, null, 2,
                null, null, null, null, null, true).maxParallel());
        assertThrows(IllegalArgumentException.class, () -> new AppConfig.Site("hh", true, "https://hh.ru/",
                null, null, 2, null, null, null, null, null, true, 17));
    }

    @Test
    void pollingSettingsKeepSingleArgumentConstructorAndValidateDirectConstruction() {
        assertEquals(new AppConfig.PollingSettings(1, 2), new AppConfig.PollingSettings(1));
        assertEquals(new AppConfig.PollingSettings(8, 2), AppConfig.PollingSettings.defaults());
        assertThrows(IllegalArgumentException.class, () -> new AppConfig.PollingSettings(0));
        assertThrows(IllegalArgumentException.class, () -> new AppConfig.PollingSettings(65));
        assertThrows(IllegalArgumentException.class, () -> new AppConfig.PollingSettings(8, 0));
        assertThrows(IllegalArgumentException.class, () -> new AppConfig.PollingSettings(8, 17));
    }

    @Test
    void loadExpandsEnvironmentRecursivelyInStringsAndArraysWithoutLeakingSecrets() throws IOException {
        Path config = tempDir.resolve("delivery.json");
        Files.writeString(config, """
                {"filters":{"excludeCompanies":["before${MISSING}after"]},"notifications":{"delivery":{
                  "batchSize":"${BATCH}",
                  "telegram":{"enabled":true,"botToken":"${TOKEN}","chatIds":[" ","${CHAT}","${MISSING}"]},
                  "email":{"enabled":true,"smtpHost":"smtp.example.org","security":" startTls ",
                           "username":"private-user","password":"${PASSWORD}","from":"sender@example.org",
                           "to":["${env:TO}"],"subjectPrefix":"Vacancies ${SUFFIX}"}
                }}}
                """, StandardCharsets.UTF_8);
        var env = Map.of("BATCH", "25", "TOKEN", "123:private-token",
                "CHAT", "  -10042 ", "PASSWORD", "secret\\$\" ${SUFFIX}", "TO", "recipient@example.org",
                "SUFFIX", "Java");

        AppConfig loaded = ConfigLoader.load(config, env::get);
        var delivery = loaded.notifications().delivery();
        assertEquals(25, delivery.batchSize());
        assertEquals(Map.of("telegram", "Telegram", "email", "Email"), delivery.channelLabels());
        assertTrue(delivery.warnings().isEmpty());
        assertEquals(env.get("TOKEN"), delivery.telegram().botToken());
        assertEquals(List.of("-10042"), delivery.telegram().chatIds());
        assertEquals(env.get("PASSWORD"), delivery.email().password());
        assertEquals("STARTTLS", delivery.email().security());
        assertEquals("Vacancies Java", delivery.email().subjectPrefix());
        assertEquals(List.of("recipient@example.org"), delivery.email().to());
        assertEquals(List.of("beforeafter"), loaded.filters().excludeCompanies());
        assertFalse(loaded.toString().contains(env.get("TOKEN")));
        assertFalse(loaded.toString().contains(env.get("PASSWORD")));
        assertFalse(loaded.toString().contains("private-user"));
    }

    @Test
    void loadParsesTelegramChatIdsFromCommaSeparatedScalarAfterEnvironmentExpansion() throws IOException {
        Path config = tempDir.resolve("telegram-scalar.json");
        Files.writeString(config, """
                {"notifications":{"delivery":{"telegram":{
                  "enabled":true,"botToken":"123:private-token",
                  "chatIds":" , ${env:CHAT_IDS},, ${MISSING}, @extra_channel , "
                }}}}
                """, StandardCharsets.UTF_8);

        var delivery = ConfigLoader.load(config, Map.of("CHAT_IDS", " -10042, @private_channel ")::get)
                .notifications().delivery();

        assertEquals(List.of("-10042", "@private_channel", "@extra_channel"), delivery.telegram().chatIds());
        assertEquals(Map.of("telegram", "Telegram"), delivery.channelLabels());
        assertTrue(delivery.warnings().isEmpty());
        assertFalse(delivery.toString().contains("@private_channel"));
    }

    @Test
    void unavailableTelegramChatIdsWarnWithoutExposingValuesOrDisablingToast() throws IOException {
        Path config = tempDir.resolve("telegram-invalid-ids.json");
        for (String field : List.of("", ",\"chatIds\":null", ",\"chatIds\":[]", ",\"chatIds\":\"\"",
                ",\"chatIds\":\" , ${MISSING_CHAT_IDS}, ,\"", ",\"chatIds\":[\" \",\"${MISSING_CHAT_IDS}\"]",
                ",\"chatIds\":123", ",\"chatIds\":true", ",\"chatIds\":{\"id\":\"@private_channel\"}",
                ",\"chatIds\":[\"@private_channel\",123]", ",\"chatIds\":[\"@private_channel\",null]",
                ",\"chatIds\":[\"@private_channel\",[\"42\"]]")) {
            Files.writeString(config, """
                    {"notifications":{"delivery":{"telegram":{
                      "enabled":true,"botToken":"123:private-token"%s
                    }}}}
                    """.formatted(field), StandardCharsets.UTF_8);

            AppConfig loaded = ConfigLoader.load(config, name -> null);
            var delivery = loaded.notifications().delivery();
            assertTrue(loaded.windowsToast(), field);
            assertTrue(delivery.telegram().enabled(), field);
            assertFalse(delivery.telegram().available(), field);
            assertTrue(delivery.channelLabels().isEmpty(), field);
            assertEquals(List.of("Канал telegram недоступен: проверьте notifications.delivery.telegram.chatIds"),
                    delivery.warnings(), field);
        }
    }

    @Test
    void unavailableEnabledChannelsWarnWithoutBreakingOtherChannelsOrToast() throws IOException {
        Path config = tempDir.resolve("bad-delivery.json");
        Files.writeString(config, """
                {"notifications":{"delivery":{
                  "telegram":{"enabled":true,"botToken":"${TOKEN}","chatIds":["42"]},
                  "email":{"enabled":true,"smtpHost":"smtp.example.org","username":"user",
                           "from":"sender@example.org","to":["recipient@example.org"]}
                }}}
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config, Map.of("TOKEN", "123:private-token")::get);
        assertTrue(loaded.windowsToast());
        var delivery = loaded.notifications().delivery();
        assertEquals(Map.of("telegram", "Telegram"), delivery.channelLabels());
        assertTrue(delivery.email().enabled());
        assertFalse(delivery.email().available());
        assertEquals(1, delivery.warnings().size());
        assertTrue(delivery.warnings().getFirst().contains("email.password"));

        var missing = ConfigLoader.load(config, name -> null)
                .notifications().delivery();
        assertTrue(missing.channelLabels().isEmpty());
        assertEquals(2, missing.warnings().size());
        assertTrue(missing.warnings().getFirst().contains("telegram.botToken"));
        assertFalse(missing.warnings().toString().contains("${"));
    }

    @Test
    void loadDoesNotExposeExpandedSecretsInConfigExceptions() throws IOException {
        Path config = tempDir.resolve("secret.json");
        Files.writeString(config, """
                {"intervalMinutes":"${PRIVATE}","sites":[{"type":"hh","url":"${PRIVATE}"}]}
                """, StandardCharsets.UTF_8);
        var env = Map.of("PRIVATE", "secret to redact");

        IOException mapping = assertThrows(IOException.class, () -> ConfigLoader.load(config, env::get));
        assertFalse(mapping.getMessage().contains(env.get("PRIVATE")));
        assertNull(mapping.getCause());

        Files.writeString(config, """
                {"sites":[{"type":"hh","url":"${PRIVATE}"}]}
                """, StandardCharsets.UTF_8);
        IOException validation = assertThrows(IOException.class, () -> ConfigLoader.load(config, env::get));
        assertFalse(validation.getMessage().contains(env.get("PRIVATE")));
        assertNull(validation.getCause());

        Files.writeString(config, """
                {"sites":[{"type":"hh","url":"https://literal secret.example"}]}
                """, StandardCharsets.UTF_8);
        IOException literal = assertThrows(IOException.class, () -> ConfigLoader.load(config, name -> null));
        assertFalse(literal.getMessage().contains("literal secret"));
        assertNull(literal.getCause());
    }

    @Test
    void loadUsesDefaultUiOptionsWhenOmittedAndAcceptsEmptyList() throws IOException {
        Path config = tempDir.resolve("ui.json");
        Files.writeString(config, """
                {"queries": [], "ui": {"windowWidth": 500}}
                """, StandardCharsets.UTF_8);
        AppConfig partial = ConfigLoader.load(config);
        assertEquals(AppConfig.UiSettings.defaults().intervalOptionsMinutes(), partial.ui().intervalOptionsMinutes());
        assertEquals(AppConfig.UiSettings.defaults().intervalPresets(), partial.ui().intervalPresets());
        assertEquals(200, partial.ui().logMaxLines());
        assertEquals(500, partial.ui().windowWidth());
        assertEquals(750, partial.ui().windowHeight());

        Files.writeString(config, """
                {"queries": [], "ui": {"intervalOptionsMinutes": [], "logMaxLines": 1}}
                """, StandardCharsets.UTF_8);
        AppConfig emptyOptions = ConfigLoader.load(config);
        assertTrue(emptyOptions.ui().intervalOptionsMinutes().isEmpty());
        assertTrue(emptyOptions.ui().intervalPresets().isEmpty());
        assertEquals(1, emptyOptions.ui().logMaxLines());
    }

    @Test
    void loadPrefersYamlPresetsToLegacyMinutes() throws IOException {
        Path config = tempDir.resolve("config.yml");
        Path local = tempDir.resolve("config.local.yaml");
        Files.writeString(config, "ui:\n  intervalOptionsMinutes: [15, 30]\n", StandardCharsets.UTF_8);
        assertEquals(List.of("15m", "30m"), ConfigLoader.load(config).ui().intervalPresets());

        Files.writeString(local, "ui:\n  intervalPresets: [15ss, 1h30mi, 2h, 2h]\n", StandardCharsets.UTF_8);
        var ui = ConfigLoader.load(config).ui();
        assertEquals(List.of("15ss", "1h30mi", "2h"), ui.intervalPresets());
        assertEquals(List.of(90, 120), ui.intervalOptionsMinutes());

        Files.writeString(local, "ui:\n  intervalPresets: []\n", StandardCharsets.UTF_8);
        assertTrue(ConfigLoader.load(config).ui().intervalPresets().isEmpty());

        Files.writeString(local, "ui:\n  intervalPresets: [not-an-interval]\n", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> ConfigLoader.load(config));
    }

    @Test
    void localConfigPathPointsToNormalizedYamlSibling() {
        Path config = Path.of("conf", "nested", "..", "CONFIG.YmL");
        Path local = Path.of("conf", "config.local.yaml").toAbsolutePath().normalize();
        assertTrue(ConfigLoader.isYaml(config));
        assertTrue(ConfigLoader.isYaml(local));
        assertFalse(ConfigLoader.isYaml(Path.of("config.json")));
        assertEquals(local, ConfigLoader.localConfigPath(config));
        assertEquals(local, ConfigLoader.localConfigPath(local));
    }

    @Test
    void loadFallsBackToDefaultBrowserUserAgentWhenBlank() throws IOException {
        Path config = tempDir.resolve("blank-agent.json");
        Files.writeString(config, """
                {"queries": [], "http": {"browserUserAgent": "   ", "retries": 2}}
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(AppConfig.HttpSettings.defaults().browserUserAgent(), loaded.http().browserUserAgent());
        assertEquals(2, loaded.http().retries());
        assertEquals(AppConfig.HttpSettings.defaults().defaultTimeoutSeconds(), loaded.http().defaultTimeoutSeconds());
    }

    @Test
    void loadAcceptsNewSettingsBoundaries() throws IOException {
        Path config = tempDir.resolve("settings-boundaries.json");
        Files.writeString(config, """
                {
                  "queries": [],
                  "http": {
                    "defaultTimeoutSeconds": 5,
                    "retries": 0,
                    "retryDelayMs": 0,
                    "maxResponseBytes": 1,
                    "hhApiPauseSeconds": 1
                  },
                  "polling": {"concurrency": 1, "maxPerHost": 1},
                  "ui": {
                    "intervalOptionsMinutes": [1],
                    "logMaxLines": 1,
                    "windowWidth": 400,
                    "windowHeight": 400
                  },
                  "notifications": {
                    "toastTimeoutSeconds": 1,
                    "maxToastTitles": 1,
                    "toastMaxLength": 1
                  }
                }
                """, StandardCharsets.UTF_8);

        AppConfig min = ConfigLoader.load(config);
        assertEquals(5, min.http().defaultTimeoutSeconds());
        assertEquals(AppConfig.HttpSettings.defaults().browserUserAgent(), min.http().browserUserAgent());
        assertEquals(0, min.http().retries());
        assertEquals(0, min.http().retryDelayMs());
        assertEquals(1, min.http().maxResponseBytes());
        assertEquals(1, min.http().hhApiPauseSeconds());
        assertEquals(new AppConfig.PollingSettings(1, 1), min.polling());
        assertEquals(List.of(1), min.ui().intervalOptionsMinutes());
        assertEquals(1, min.ui().logMaxLines());
        assertEquals(400, min.ui().windowWidth());
        assertEquals(400, min.ui().windowHeight());
        assertEquals(new AppConfig.NotificationSettings(true, 1, 1, 1), min.notifications());

        Files.writeString(config, """
                {
                  "queries": [],
                  "http": {
                    "defaultTimeoutSeconds": 300,
                    "browserUserAgent": "Agent/1.0",
                    "retries": 10,
                    "retryDelayMs": 60000,
                    "maxResponseBytes": 134217728,
                    "hhApiPauseSeconds": 86400
                  },
                  "polling": {"concurrency": 64, "maxPerHost": 16},
                  "ui": {
                    "intervalOptionsMinutes": [1440],
                    "logMaxLines": 10000,
                    "windowWidth": 4000,
                    "windowHeight": 4000
                  },
                  "notifications": {
                    "windowsToast": false,
                    "toastTimeoutSeconds": 300,
                    "maxToastTitles": 50,
                    "toastMaxLength": 4000
                  }
                }
                """, StandardCharsets.UTF_8);

        AppConfig max = ConfigLoader.load(config);
        assertEquals(new AppConfig.HttpSettings(300, "Agent/1.0", 10, 60000, 134217728, 86400), max.http());
        assertEquals(new AppConfig.PollingSettings(64, 16), max.polling());
        assertEquals(List.of(1440), max.ui().intervalOptionsMinutes());
        assertEquals(10000, max.ui().logMaxLines());
        assertEquals(4000, max.ui().windowWidth());
        assertEquals(4000, max.ui().windowHeight());
        assertEquals(new AppConfig.NotificationSettings(false, 300, 50, 4000), max.notifications());
        assertFalse(max.windowsToast());
    }

    @Test
    void loadRejectsInvalidNewSettings() throws IOException {
        Path config = tempDir.resolve("bad-settings.json");
        List<String> invalidConfigs = List.of(
                "{\"queries\":[],\"http\":{\"defaultTimeoutSeconds\":4}}",
                "{\"queries\":[],\"http\":{\"defaultTimeoutSeconds\":301}}",
                "{\"queries\":[],\"http\":{\"retries\":-1}}",
                "{\"queries\":[],\"http\":{\"retries\":11}}",
                "{\"queries\":[],\"http\":{\"retryDelayMs\":-1}}",
                "{\"queries\":[],\"http\":{\"retryDelayMs\":60001}}",
                "{\"queries\":[],\"http\":{\"maxResponseBytes\":0}}",
                "{\"queries\":[],\"http\":{\"maxResponseBytes\":134217729}}",
                "{\"queries\":[],\"http\":{\"hhApiPauseSeconds\":0}}",
                "{\"queries\":[],\"http\":{\"hhApiPauseSeconds\":86401}}",
                "{\"queries\":[],\"http\":{\"browserUserAgent\":\"Bad\\nAgent\"}}",
                "{\"queries\":[],\"polling\":{\"concurrency\":0}}",
                "{\"queries\":[],\"polling\":{\"concurrency\":65}}",
                "{\"polling\":{\"maxPerHost\":0}}",
                "{\"polling\":{\"maxPerHost\":17}}",
                "{\"polling\":{\"maxPerHost\":1.5}}",
                "{\"queries\":[],\"ui\":{\"intervalOptionsMinutes\":[0]}}",
                "{\"queries\":[],\"ui\":{\"intervalOptionsMinutes\":[-5]}}",
                "{\"queries\":[],\"ui\":{\"intervalOptionsMinutes\":[null]}}",
                "{\"queries\":[],\"ui\":{\"logMaxLines\":0}}",
                "{\"queries\":[],\"ui\":{\"logMaxLines\":10001}}",
                "{\"queries\":[],\"ui\":{\"windowWidth\":399}}",
                "{\"queries\":[],\"ui\":{\"windowWidth\":4001}}",
                "{\"queries\":[],\"ui\":{\"windowHeight\":399}}",
                "{\"queries\":[],\"ui\":{\"windowHeight\":4001}}",
                "{\"queries\":[],\"notifications\":{\"toastTimeoutSeconds\":0}}",
                "{\"queries\":[],\"notifications\":{\"toastTimeoutSeconds\":301}}",
                "{\"queries\":[],\"notifications\":{\"maxToastTitles\":0}}",
                "{\"queries\":[],\"notifications\":{\"maxToastTitles\":51}}",
                "{\"queries\":[],\"notifications\":{\"toastMaxLength\":0}}",
                "{\"queries\":[],\"notifications\":{\"toastMaxLength\":4001}}"
        );
        for (String json : invalidConfigs) {
            Files.writeString(config, json, StandardCharsets.UTF_8);
            IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config), json);
            assertNotNull(error.getMessage(), json);
            assertTrue(error.getMessage().contains("Некорректный конфиг"), json);
        }
    }

    @Test
    void loadPointsSiteTemplatesDirToSourcesSiblingOfConfig() throws IOException {
        Path configDir = tempDir.resolve("nested/config");
        Path config = configDir.resolve("config.json");
        Files.createDirectories(configDir);
        Files.writeString(config, """
                {
                  "queries": [],
                  "sites": [
                    {"type": "hh", "enabled": true, "url": "https://hh.ru/"},
                    {"type": "habr", "enabled": false, "url": "ftp://ignored"}
                  ]
                }
                """, StandardCharsets.UTF_8);

        AppConfig loaded = ConfigLoader.load(config);
        Path expected = configDir.toAbsolutePath().normalize().resolve("sources");

        assertEquals(2, loaded.sites().size());
        assertEquals(expected, loaded.sites().get(0).templatesDir());
        assertEquals(expected, loaded.sites().get(1).templatesDir());
        assertTrue(expected.isAbsolute());
    }

    @Test
    void defaultsSetSiteTemplatesDirNextToConfig() throws IOException {
        Path config = tempDir.resolve("custom/config.json");
        AppConfig defaults = ConfigLoader.defaults(config);
        Path expected = config.toAbsolutePath().normalize().getParent().resolve("sources");

        assertFalse(defaults.sites().isEmpty());
        assertTrue(defaults.sites().stream().allMatch(site -> expected.equals(site.templatesDir())));
    }

    private AppConfig loadLegacyDefaultJson() throws IOException {
        Path config = tempDir.resolve("legacy-default.json");
        try (var stream = ConfigLoader.class.getResourceAsStream("/default-config.json")) {
            assertNotNull(stream);
            Files.copy(stream, config);
        }
        return ConfigLoader.load(config, name -> null);
    }

    @Test
    void parseIntervalSupportsAllUnitsAndTrimsCase() {
        assertEquals(Duration.ofSeconds(30), ConfigLoader.parseInterval("30s", null));
        assertEquals(Duration.ofMinutes(15), ConfigLoader.parseInterval("15m", null));
        assertEquals(Duration.ofHours(12), ConfigLoader.parseInterval("12h", null));
        assertEquals(Duration.ofDays(2), ConfigLoader.parseInterval("2d", null));
        assertEquals(Duration.ofMinutes(5), ConfigLoader.parseInterval(" 5M ", 99L));
        assertEquals(Duration.ofHours(1), ConfigLoader.parseInterval("01H", null));
    }

    @Test
    void parseIntervalUsesMinutesOrTwelveHourDefaultWhenIntervalAbsent() {
        assertEquals(Duration.ofHours(12), ConfigLoader.parseInterval(null, null));
        assertEquals(Duration.ofMinutes(7), ConfigLoader.parseInterval(null, 7L));
        assertEquals(Duration.ofHours(3), ConfigLoader.parseInterval("3h", 45L));
    }

    @Test
    void parseIntervalSupportsCombinedTokensAndUnitAliases() {
        assertEquals(Duration.ofMinutes(90), ConfigLoader.parseInterval("1h30m", null));
        assertEquals(Duration.ofHours(26), ConfigLoader.parseInterval("1d 2h", null));
        assertEquals(Duration.ofMinutes(45), ConfigLoader.parseInterval("45mi", null));
        assertEquals(Duration.ofSeconds(90), ConfigLoader.parseInterval("90ss", null));
        assertEquals(Duration.ofMinutes(30).plusSeconds(5), ConfigLoader.parseInterval(" 30MI\t5Ss ", null));
    }

    @Test
    void parseIntervalRejectsInvalidValues() {
        List<String> invalidIntervals = List.of(
                "", " ", "12", "h", "0s", "0m", "-5m", "1.5h", "5w", "abc", "12ms",
                "0h0mi0ss", "1h+30m", "1h 2", "1h,30m", "1h30m!", "9223372036854775s808s",
                "99999999999999999999h", "9223372036854775807d");
        for (String invalid : invalidIntervals) {
            assertThrows(IllegalArgumentException.class,
                    () -> ConfigLoader.parseInterval(invalid, null), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> ConfigLoader.parseInterval(null, 0L));
        assertThrows(IllegalArgumentException.class, () -> ConfigLoader.parseInterval(null, -1L));
    }
}
