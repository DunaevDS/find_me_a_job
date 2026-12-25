package com.jobwatcher.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlConfigLoaderTest {
    @TempDir
    Path tempDir;

    @Test
    void themeDefaultsToLightAndLocalThemeOverridesSharedTheme() throws IOException {
        Path config = write("config.yaml", "ui: {windowWidth: 970}\n");
        assertEquals("light", ConfigLoader.load(config).ui().theme());
        assertEquals("light", new AppConfig.UiSettings(List.of(60), 200, 1200, 750).theme());
        assertEquals("light", new AppConfig.UiSettings(List.of(60), 200, 1200, 750, List.of("1h")).theme());

        write("config.yaml", "ui: {windowWidth: 970, theme: gray}\n");
        assertEquals("gray", ConfigLoader.load(config).ui().theme());

        write("config.local.yaml", "ui: {theme: '${THEME}'}\n");
        var ui = ConfigLoader.load(config, name -> "oled").ui();
        assertEquals("oled", ui.theme());
        assertEquals(970, ui.windowWidth());
    }

    @Test
    void rejectsInvalidThemeValuesWithoutEchoingTheInput() throws IOException {
        for (String value : List.of("UNSUPPORTED_VALUE", "'gray '", "GRAY", "42", "false", "[]", "null", "''")) {
            Path config = write("config.yaml", "ui: {theme: " + value + "}\n");
            var failure = assertThrows(IOException.class, () -> ConfigLoader.load(config), value);
            assertTrue(failure.getMessage().contains("ui.theme"));
            assertFalse(failure.getMessage().contains("UNSUPPORTED_VALUE"));
        }
    }

    @Test
    void normalizesTablePreferencesAndKeepsThemWhenChangingTheme() throws IOException {
        Path config = write("config.yaml", "ui: {theme: gray, windowWidth: 970, levelFilter: [senior]}\n");
        write("config.local.yaml", """
                ui:
                  hiddenColumns: [' Company ', TITLE, unknown, null, company, salary]
                  levelFilter: [Middle, none, unknown, middle]
                """);

        var loaded = ConfigLoader.load(config);
        assertEquals(List.of("company", "salary"), loaded.ui().hiddenColumns());
        assertEquals(List.of("middle", "none"), loaded.ui().levelFilter());
        assertEquals(970, loaded.ui().windowWidth());
        var themed = loaded.withTheme("oled").ui();
        assertEquals("oled", themed.theme());
        assertEquals(loaded.ui().hiddenColumns(), themed.hiddenColumns());
        assertEquals(loaded.ui().levelFilter(), themed.levelFilter());
        var legacy = new AppConfig.UiSettings(List.of(60), 200, 1200, 750, List.of("1h"), "gray");
        assertEquals(List.of(), legacy.hiddenColumns());
        assertEquals(List.of(), legacy.levelFilter());
    }

    @Test
    void loadsCompanyFilterOverrideAndPreservesItWhenChangingTheme() throws IOException {
        Path config = write("config.yaml", "ui: {companyFilter: [Shared]}\n");
        assertEquals(List.of("Shared"), ConfigLoader.load(config).ui().companyFilter());
        write("config.local.yaml", "ui: {companyFilter: [' Acme ', acme, Acme, null, '', '  ']}\n");

        var loaded = ConfigLoader.load(config);
        assertEquals(List.of("Acme", "acme", ""), loaded.ui().companyFilter());
        assertEquals(loaded.ui().companyFilter(), loaded.withTheme("oled").ui().companyFilter());
        assertEquals(List.of(), AppConfig.UiSettings.defaults().companyFilter());
        var oldSignature = new AppConfig.UiSettings(List.of(60), 200, 1200, 750, List.of("1h"), "gray",
                List.of("salary"), List.of("senior"));
        assertEquals(List.of(), oldSignature.companyFilter());
    }

    @Test
    void loadsYamlWithCommentsAndDefaultsAndKeepsLocalOverrides() throws IOException {
        Path config = write("config.yaml", """
                # Общий конфиг с комментариями.
                interval: 30m   # интервал можно менять без пересборки
                runOnStart: false
                categories:
                  - id: java
                    queries:
                      - text: java
                        expandLevels: false
                levelWords: [junior, middle]
                sites:
                  - type: hh
                    enabled: true
                    url: "https://hh.ru/"
                    maxPages: 2
                notifications:
                  windowsToast: false
                """);
        write("config.local.yaml", """
                polling:
                  concurrency: 3
                """);

        AppConfig loaded = ConfigLoader.load(config);

        assertEquals(Duration.ofMinutes(30), loaded.interval());
        assertFalse(loaded.runOnStart());
        assertTrue(loaded.queries().isEmpty());
        assertEquals(1, loaded.categories().size());
        assertEquals("java", loaded.categories().getFirst().id());
        assertEquals(List.of(new AppConfig.Query("java", false)), loaded.categories().getFirst().queries());
        assertEquals(List.of("junior", "middle"), loaded.levelWords());
        assertEquals(1, loaded.sites().size());
        assertEquals("hh", loaded.sites().getFirst().type());
        assertTrue(loaded.sites().getFirst().enabled());
        assertEquals("https://hh.ru/", loaded.sites().getFirst().url());
        assertEquals(2, loaded.sites().getFirst().maxPages());
        assertFalse(loaded.windowsToast());
        assertEquals(3, loaded.polling().concurrency());
        assertEquals(tempDir.resolve("data").toAbsolutePath().normalize(), loaded.dataDir());
        assertTrue(loaded.loadWarnings().isEmpty(), loaded.loadWarnings().toString());
        assertTrue(loaded.notifications().delivery().warnings().isEmpty());
    }

    @Test
    void deepMergesLocalOverridingScalarsAndListsButPreservingNestedMaps() throws IOException {
        Path config = write("config.yaml", """
                interval: 30m
                runOnStart: false
                categories:
                  - id: java
                    queries:
                      - text: java
                        expandLevels: false
                levelWords: [junior, middle]
                userAgent: "${AGENT}"
                filters:
                  includeKeywords: [java, jvm]
                  excludeKeywords: [intern]
                  excludeCompanies: [Bad]
                http:
                  defaultTimeoutSeconds: 30
                  retries: 2
                notifications:
                  windowsToast: false
                  delivery:
                    batchSize: 7
                    telegram:
                      enabled: false
                      apiBase: https://api.telegram.org
                      timeoutSeconds: 15
                storage:
                  dataDir: shared-data
                """);
        write("config.local.yaml", """
                interval: 2h
                levelWords: [senior]
                filters:
                  excludeCompanies: [Worse]
                http:
                  retries: 5
                notifications:
                  windowsToast: true
                  delivery:
                    telegram:
                      enabled: true
                      botToken: "${BOT_TOKEN}"
                      chatIds: ["${CHAT_ID}"]
                storage:
                  dataDir: local-data
                """);
        var env = Map.of("AGENT", "TestAgent/1.0", "BOT_TOKEN", "12345:secret-token", "CHAT_ID", " 42 ");

        AppConfig loaded = ConfigLoader.load(config, env::get);

        assertEquals(Duration.ofHours(2), loaded.interval());
        assertFalse(loaded.runOnStart());
        assertTrue(loaded.queries().isEmpty());
        assertEquals(List.of(new AppConfig.Query("java", false)),
                loaded.categories().getFirst().queries());
        assertEquals(List.of("senior"), loaded.levelWords());
        assertEquals("TestAgent/1.0", loaded.userAgent());
        assertEquals(List.of("java", "jvm"), loaded.filters().includeKeywords());
        assertEquals(List.of("intern"), loaded.filters().excludeKeywords());
        assertEquals(List.of("Worse"), loaded.filters().excludeCompanies());
        assertEquals(30, loaded.http().defaultTimeoutSeconds());
        assertEquals(5, loaded.http().retries());
        assertTrue(loaded.windowsToast());

        var delivery = loaded.notifications().delivery();
        assertEquals(7, delivery.batchSize());
        assertTrue(delivery.telegram().enabled());
        assertEquals(env.get("BOT_TOKEN"), delivery.telegram().botToken());
        assertEquals(List.of("42"), delivery.telegram().chatIds());
        assertEquals("https://api.telegram.org", delivery.telegram().apiBase());
        assertEquals(15, delivery.telegram().timeoutSeconds());
        assertFalse(delivery.email().enabled());
        assertEquals(Map.of("telegram", "Telegram"), delivery.channelLabels());
        assertTrue(delivery.warnings().isEmpty());
        assertEquals(tempDir.resolve("local-data").toAbsolutePath().normalize(), loaded.dataDir());
        assertTrue(loaded.loadWarnings().isEmpty(), loaded.loadWarnings().toString());
        assertFalse(loaded.toString().contains(env.get("BOT_TOKEN")));
    }

    @Test
    void loadMissingLocalYamlWarnsWithoutFailing() throws IOException {
        Path config = write("config.yaml", """
                interval: 1h
                queries:
                  - text: java
                """);

        AppConfig loaded = ConfigLoader.load(config, name -> null);

        assertEquals(Duration.ofHours(1), loaded.interval());
        List<String> warnings = loaded.loadWarnings();
        assertFalse(warnings.isEmpty(), "отсутствие личного конфига должно давать предупреждение");
        assertTrue(warnings.stream().anyMatch(warning -> {
            String lower = warning.toLowerCase(Locale.ROOT);
            return lower.contains("local") || lower.contains("не найден");
        }), warnings.toString());
        assertTrue(loaded.notifications().delivery().warnings().isEmpty());
    }

    @Test
    void brokenYamlAndBrokenLocalThrowSafeIOException() throws IOException {
        Path config = write("config.yaml", """
                interval: 1h
                notifications:
                  delivery:
                    email:
                      password: "super-secret-password"
                """);
        write("config.local.yaml", """
                polling:
                  concurrency: 2
                """);
        AppConfig valid = ConfigLoader.load(config, name -> null);
        assertEquals(Duration.ofHours(1), valid.interval());

        write("config.local.yaml", """
                notifications:
                  delivery:
                    email:
                      password: "super-secret-password"
                    broken: [unclosed
                """);
        IOException localError = assertThrows(IOException.class, () -> ConfigLoader.load(config, name -> null));
        assertNotNull(localError.getMessage());
        assertFalse(localError.getMessage().contains("super-secret-password"));
        assertNull(localError.getCause());

        Files.delete(tempDir.resolve("config.local.yaml"));
        write("config.yaml", """
                interval: "1h"
                broken: [unclosed
                password: "super-secret-password"
                """);
        IOException commonError = assertThrows(IOException.class, () -> ConfigLoader.load(config, name -> null));
        assertNotNull(commonError.getMessage());
        assertFalse(commonError.getMessage().contains("super-secret-password"));
        assertNull(commonError.getCause());
    }

    @Test
    void emptyOrCommentOnlyLocalYamlIsAllowedButNullAndScalarAreRejected() throws IOException {
        Path config = write("config.yaml", """
                interval: 1h
                queries:
                  - text: java
                categories:
                  - id: java
                    queries:
                      - text: java
                """);
        Path local = write("config.local.yaml", "# только комментарий\n");
        AppConfig commented = ConfigLoader.load(config, name -> null);
        assertEquals(Duration.ofHours(1), commented.interval());
        assertTrue(commented.loadWarnings().isEmpty(), commented.loadWarnings().toString());

        Files.writeString(local, "", StandardCharsets.UTF_8);
        AppConfig empty = ConfigLoader.load(config, name -> null);
        assertEquals(Duration.ofHours(1), empty.interval());
        assertTrue(empty.loadWarnings().isEmpty(), empty.loadWarnings().toString());

        for (String invalid : List.of("null\n", "just-string\n", "- item\n")) {
            Files.writeString(local, invalid, StandardCharsets.UTF_8);
            IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config, name -> null), invalid);
            assertNotNull(error.getMessage());
            assertNull(error.getCause());
        }
    }

    @Test
    void legacyJsonIgnoresLocalYamlOverlayAndKeepsWorking() throws IOException {
        Path json = write("config.json", """
                {"interval":"30m","queries":[{"text":"java","expandLevels":false}]}
                """);
        // В JSON-режиме local-оверлей не читается, даже если файл рядом сломан.
        write("config.local.yaml", """
                interval: 2h
                queries: [broken
                """);

        AppConfig loaded = ConfigLoader.load(json, name -> null);

        assertEquals(Duration.ofMinutes(30), loaded.interval());
        assertEquals(List.of(new AppConfig.Query("java", false)), loaded.queries());
        assertTrue(loaded.loadWarnings().isEmpty(), loaded.loadWarnings().toString());
    }

    @Test
    void loadsYamlWithEnvironmentExpansionInLocalWithoutLeakingSecrets() throws IOException {
        Path config = write("config.yaml", """
                queries: []
                emailProviders:
                  yandex:
                    smtpHost: smtp.yandex.ru
                    smtpPort: 465
                    security: SSL
                notifications:
                  windowsToast: true
                """);
        write("config.local.yaml", """
                notifications:
                  delivery:
                    telegram:
                      enabled: true
                      botToken: "${BOT_TOKEN}"
                      chatIds: ["${CHAT_ID}"]
                    email:
                      enabled: true
                      provider: yandex
                      username: "user@yandex.ru"
                      password: "${PASSWORD}"
                      from: "user@yandex.ru"
                      to: ["${TO}"]
                """);
        var env = Map.of("BOT_TOKEN", "123:private-token", "CHAT_ID", " -10042 ",
                "PASSWORD", "p@ss word", "TO", "recipient@example.org");

        AppConfig loaded = ConfigLoader.load(config, env::get);

        var delivery = loaded.notifications().delivery();
        assertEquals(Map.of("telegram", "Telegram", "email", "Email"), delivery.channelLabels());
        assertTrue(delivery.warnings().isEmpty(), delivery.warnings().toString());
        assertEquals(env.get("BOT_TOKEN"), delivery.telegram().botToken());
        assertEquals(List.of("-10042"), delivery.telegram().chatIds());
        assertEquals(env.get("PASSWORD"), delivery.email().password());
        assertEquals(List.of("recipient@example.org"), delivery.email().to());
        assertEquals("smtp.yandex.ru", delivery.email().smtpHost());
        assertEquals(465, delivery.email().smtpPort());
        assertEquals("SSL", delivery.email().security());
        assertFalse(loaded.toString().contains(env.get("BOT_TOKEN")));
        assertFalse(loaded.toString().contains(env.get("PASSWORD")));
    }

    @Test
    void localTelegramChatIdsScalarReplacesCommonArrayBeforeEnvironmentExpansion() throws IOException {
        Path config = write("config.yaml", """
                notifications:
                  delivery:
                    telegram:
                      enabled: true
                      botToken: "123:private-token"
                      chatIds: ["${COMMON_CHAT_ID}"]
                """);
        write("config.local.yaml", """
                notifications:
                  delivery:
                    telegram:
                      chatIds: "${LOCAL_CHAT_IDS}"
                """);

        var delivery = ConfigLoader.load(config, name -> {
            assertEquals("LOCAL_CHAT_IDS", name);
            return " -10042, , @local_channel ";
        }).notifications().delivery();

        assertEquals(List.of("-10042", "@local_channel"), delivery.telegram().chatIds());
        assertEquals(Map.of("telegram", "Telegram"), delivery.channelLabels());
        assertTrue(delivery.warnings().isEmpty());
    }

    @Test
    void resolvesKnownEmailProvidersFromCommonPresetsWithLocalCredentials() throws IOException {
        record Preset(String provider, String host, int port, String security) { }
        List<Preset> presets = List.of(
                new Preset("yandex", "smtp.yandex.ru", 465, "SSL"),
                new Preset("mailru", "smtp.mail.ru", 465, "SSL"),
                new Preset("gmail", "smtp.gmail.com", 587, "STARTTLS"));
        for (Preset preset : presets) {
            writeProvidersConfig();
            write("config.local.yaml", """
                    notifications:
                      delivery:
                        email:
                          enabled: true
                          provider: %s
                          username: user@example.test
                          password: secret
                          from: user@example.test
                          to: [recipient@example.test]
                    """.formatted(preset.provider()));

            AppConfig loaded = ConfigLoader.load(tempDir.resolve("config.yaml"), name -> null);

            var email = loaded.notifications().delivery().email();
            assertTrue(email.enabled(), preset.provider());
            assertTrue(email.available(), preset.provider() + ": "
                    + loaded.notifications().delivery().warnings());
            assertEquals(preset.host(), email.smtpHost(), preset.provider());
            assertEquals(preset.port(), email.smtpPort(), preset.provider());
            assertEquals(preset.security(), email.security(), preset.provider());
            assertTrue(loaded.notifications().delivery().warnings().isEmpty(), preset.provider());
            assertEquals(List.of("email"),
                    List.copyOf(loaded.notifications().delivery().channelLabels().keySet()));
            assertTrue(loaded.loadWarnings().isEmpty(), loaded.loadWarnings().toString());
        }
    }

    @Test
    void explicitEmailSmtpFieldsOverrideProviderPreset() throws IOException {
        writeProvidersConfig();
        write("config.local.yaml", """
                notifications:
                  delivery:
                    email:
                      enabled: true
                      provider: gmail
                      smtpHost: smtp.override.test
                      smtpPort: 2525
                      security: NONE
                      username: user@example.test
                      password: secret
                      from: user@example.test
                      to: [recipient@example.test]
                """);

        AppConfig loaded = ConfigLoader.load(tempDir.resolve("config.yaml"), name -> null);

        var email = loaded.notifications().delivery().email();
        assertTrue(email.available(), loaded.notifications().delivery().warnings().toString());
        assertEquals("smtp.override.test", email.smtpHost());
        assertEquals(2525, email.smtpPort());
        assertEquals("NONE", email.security());
        assertTrue(loaded.notifications().delivery().warnings().isEmpty());
    }

    @Test
    void customProviderUsesExplicitSmtpFieldsAndWarnsWhenTheyAreMissing() throws IOException {
        writeProvidersConfig();
        Path local = write("config.local.yaml", """
                notifications:
                  delivery:
                    email:
                      enabled: true
                      provider: custom
                      smtpHost: smtp.custom.test
                      smtpPort: 587
                      security: STARTTLS
                      username: user@example.test
                      password: secret
                      from: user@example.test
                      to: [recipient@example.test]
                """);

        AppConfig explicit = ConfigLoader.load(tempDir.resolve("config.yaml"), name -> null);
        var email = explicit.notifications().delivery().email();
        assertTrue(email.available(), explicit.notifications().delivery().warnings().toString());
        assertEquals("smtp.custom.test", email.smtpHost());
        assertEquals(587, email.smtpPort());
        assertEquals("STARTTLS", email.security());
        assertTrue(explicit.notifications().delivery().warnings().isEmpty());

        Files.writeString(local, """
                notifications:
                  delivery:
                    email:
                      enabled: true
                      provider: custom
                      username: user@example.test
                      password: secret
                      from: user@example.test
                      to: [recipient@example.test]
                """, StandardCharsets.UTF_8);
        AppConfig missingFields = ConfigLoader.load(tempDir.resolve("config.yaml"), name -> null);
        var missingDelivery = missingFields.notifications().delivery();
        assertFalse(missingDelivery.email().available());
        assertFalse(missingDelivery.warnings().isEmpty());
        assertTrue(missingDelivery.warnings().stream().anyMatch(w -> w.contains("email.")),
                missingDelivery.warnings().toString());

        Files.writeString(local, """
                notifications:
                  delivery:
                    email:
                      enabled: true
                      provider: custom
                      smtpHost: smtp.custom.test
                      username: user@example.test
                      password: secret
                      from: user@example.test
                      to: [recipient@example.test]
                """, StandardCharsets.UTF_8);
        AppConfig missingPort = ConfigLoader.load(tempDir.resolve("config.yaml"), name -> null);
        var missingPortDelivery = missingPort.notifications().delivery();
        assertFalse(missingPortDelivery.email().available(),
                "для custom обязательны явные smtpHost и smtpPort");
        assertTrue(missingPortDelivery.warnings().stream().anyMatch(w -> w.contains("email.")),
                missingPortDelivery.warnings().toString());
    }

    @Test
    void unknownProviderWarnsViaDeliveryWarningsWithoutBreakingOtherChannels() throws IOException {
        writeProvidersConfig();
        write("config.local.yaml", """
                notifications:
                  windowsToast: true
                  delivery:
                    batchSize: 5
                    telegram:
                      enabled: true
                      botToken: "123456:valid-token"
                      chatIds: ["1001"]
                    email:
                      enabled: true
                      provider: unknown-mail
                      username: user@example.test
                      password: secret
                      from: user@example.test
                      to: [recipient@example.test]
                """);

        AppConfig loaded = ConfigLoader.load(tempDir.resolve("config.yaml"), name -> null);

        var delivery = loaded.notifications().delivery();
        assertTrue(loaded.windowsToast());
        assertFalse(delivery.email().available());
        assertEquals(Map.of("telegram", "Telegram"), delivery.channelLabels());
        assertEquals(1, delivery.warnings().size(), delivery.warnings().toString());
        String warning = delivery.warnings().getFirst();
        assertTrue(warning.contains("email") && warning.contains("provider"), warning);
        assertFalse(delivery.warnings().toString().contains("secret"));
        assertFalse(loaded.toString().contains("secret"));
        assertFalse(loaded.toString().contains("valid-token"));
        assertTrue(loaded.loadWarnings().isEmpty(), loaded.loadWarnings().toString());
    }

    @Test
    void defaultsUseBuiltInYamlAndIgnoreLocalOverlay() throws IOException {
        write("config.local.yaml", """
                interval: 2h
                runOnStart: false
                categories:
                  - id: java
                    queries:
                      - text: local
                """);

        AppConfig defaults = ConfigLoader.defaults(tempDir.resolve("config.yaml"));

        assertEquals(Duration.ofHours(12), defaults.interval());
        assertTrue(defaults.runOnStart());
        assertTrue(defaults.queries().isEmpty());
        assertTrue(defaults.categories().isEmpty());
        assertTrue(defaults.levelWords().isEmpty());
        assertTrue(defaults.sites().stream().anyMatch(site -> site.type().equals("hh")));
        assertTrue(defaults.loadWarnings().stream()
                .anyMatch(warning -> warning.toLowerCase(Locale.ROOT).contains("категор")),
                defaults.loadWarnings().toString());
    }

    @Test
    void loadMissingYamlCreatesSampleWithoutLocalExample() throws IOException {
        Path dir = tempDir.resolve("nested");
        Path config = dir.resolve("config.yaml");

        IOException error = assertThrows(IOException.class, () -> ConfigLoader.load(config, name -> null));

        assertTrue(Files.isRegularFile(config), "должен быть создан пример config.yaml");
        assertTrue(Files.size(config) > 0, "пример config.yaml не должен быть пустым");
        String absolute = config.toAbsolutePath().normalize().toString();
        assertNotNull(error.getMessage());
        assertTrue(error.getMessage().contains(absolute), error.getMessage());
        assertFalse(Files.exists(dir.resolve("config.local.example.yaml")),
                "пример локального конфига не должен создаваться");
        assertFalse(Files.exists(dir.resolve("config.local.yaml")),
                "личный конфиг не должен создаваться автоматически");

        AppConfig loaded = ConfigLoader.load(config, name -> null);
        assertTrue(loaded.categories().isEmpty());
        assertFalse(loaded.loadWarnings().isEmpty());
        assertTrue(loaded.loadWarnings().stream()
                .anyMatch(warning -> warning.toLowerCase(Locale.ROOT).contains("категор")),
                loaded.loadWarnings().toString());
    }

    @Test
    void yamlWithoutCategoriesLoadsEmptyQueriesAndWarnsAboutCategoriesAndMissingLocal() throws IOException {
        Path config = write("config.yaml", """
                interval: 1h
                queries:
                  - text: java
                levelWords: [junior]
                """);

        AppConfig loaded = ConfigLoader.load(config, name -> null);

        assertTrue(loaded.categories().isEmpty());
        assertTrue(loaded.queries().isEmpty());
        assertEquals(List.of("junior"), loaded.levelWords());
        List<String> warnings = loaded.loadWarnings();
        assertTrue(warnings.stream().anyMatch(warning -> warning.toLowerCase(Locale.ROOT).contains("категор")),
                warnings.toString());
        assertTrue(warnings.stream().anyMatch(warning -> {
            String lower = warning.toLowerCase(Locale.ROOT);
            return lower.contains("local") || lower.contains("не найден");
        }), warnings.toString());
    }

    @Test
    void mergesSitesByTypeWithLocalOverridesAndReplacesOtherLists() throws IOException {
        Path config = write("config.yaml", """
                interval: 1h
                categories:
                  - id: java
                    queries:
                      - text: java
                  - id: support
                    queries:
                      - text: support
                levelWords: [junior, middle]
                sites:
                  - {type: hh, enabled: true, url: "https://hh.ru/", area: Тюмень, areaId: 95, maxPages: 2}
                  - {type: habr, enabled: true, url: "https://career.habr.com", maxPages: 2}
                  - {type: trudvsem, enabled: true, url: "https://trudvsem.ru/", maxPages: 1}
                """);
        write("config.local.yaml", """
                categories:
                  - id: ops
                    queries:
                      - text: operator
                levelWords: [senior]
                sites:
                  - {type: HH, maxPages: 5}
                  - {type: trudvsem, region: "7200000000000"}
                  - {type: dreamjob, enabled: false, url: "https://dreamjob.ru/", maxPages: 1}
                """);

        AppConfig loaded = ConfigLoader.load(config, name -> null);

        assertEquals(List.of("ops"), loaded.categories().stream().map(AppConfig.Category::id).toList());
        assertEquals(List.of(new AppConfig.Query("operator", false)), loaded.categories().getFirst().queries());
        assertEquals(List.of("senior"), loaded.levelWords());
        assertTrue(loaded.loadWarnings().isEmpty(), loaded.loadWarnings().toString());

        assertEquals(List.of("hh", "habr", "trudvsem", "dreamjob"),
                loaded.sites().stream().map(AppConfig.Site::type).toList());

        AppConfig.Site hh = loaded.sites().get(0);
        assertTrue(hh.enabled());
        assertEquals("https://hh.ru/", hh.url());
        assertEquals("Тюмень", hh.area());
        assertEquals(Integer.valueOf(95), hh.areaId());
        assertEquals(5, hh.maxPages(), "поле из локального конфига переопределяет значение по типу");

        AppConfig.Site habr = loaded.sites().get(1);
        assertTrue(habr.enabled());
        assertEquals("https://career.habr.com", habr.url());
        assertEquals(2, habr.maxPages(), "сайт без локального переопределения сохраняется");

        AppConfig.Site trudvsem = loaded.sites().get(2);
        assertTrue(trudvsem.enabled());
        assertEquals("https://trudvsem.ru/", trudvsem.url());
        assertEquals("7200000000000", trudvsem.region());
        assertEquals(1, trudvsem.maxPages());

        AppConfig.Site dreamjob = loaded.sites().get(3);
        assertFalse(dreamjob.enabled());
        assertEquals("https://dreamjob.ru/", dreamjob.url());
        assertEquals(1, dreamjob.maxPages());
    }

    @Test
    void resolveSupportsExplicitYamlAndSystemProperty() {
        String previous = System.getProperty("jobwatcher.config");
        try {
            Path explicit = Path.of("relative", "config.yaml");
            assertEquals(explicit.toAbsolutePath().normalize(), ConfigLoader.resolve(explicit));

            Path configured = tempDir.resolve("custom/config.yml");
            System.setProperty("jobwatcher.config", configured.toString());
            assertEquals(configured.toAbsolutePath().normalize(), ConfigLoader.resolve(null));

            Path explicitJson = tempDir.resolve("legacy.json");
            assertEquals(explicitJson.toAbsolutePath().normalize(), ConfigLoader.resolve(explicitJson));
        } finally {
            if (previous == null) System.clearProperty("jobwatcher.config");
            else System.setProperty("jobwatcher.config", previous);
        }
    }

    private Path writeProvidersConfig() throws IOException {
        return write("config.yaml", """
                queries: []
                categories:
                  - id: java
                    queries:
                      - text: java
                emailProviders:
                  yandex:
                    smtpHost: smtp.yandex.ru
                    smtpPort: 465
                    security: SSL
                  mailru:
                    smtpHost: smtp.mail.ru
                    smtpPort: 465
                    security: SSL
                  gmail:
                    smtpHost: smtp.gmail.com
                    smtpPort: 587
                    security: STARTTLS
                notifications:
                  windowsToast: false
                """);
    }

    private Path write(String name, String content) throws IOException {
        Path path = tempDir.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
        return path;
    }
}
