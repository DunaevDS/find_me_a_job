package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.model.Vacancy;
import com.jobwatcher.source.VacancySource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PollSchedulerTest {
    @TempDir Path temp;

    private final LinkedBlockingQueue<PollScheduler.State> states = new LinkedBlockingQueue<>();
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final List<String> queries = new CopyOnWriteArrayList<>();

    @Test
    void reloadRetainsUncheckedIdsAndChecksNewOnesInConfigOrder() throws Exception {
        configure("12h", "data", List.of("java", "support", "removed"),
                List.of(site("hh", true), site("habr", true), site("workaem", true)));
        try (var scheduler = scheduler(Map.of("hh", recordingSource(), "habr", recordingSource(),
                "workaem", recordingSource(), "vacario", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            assertEquals(List.of("java", "support", "removed"), List.copyOf(ready.activeCategoryIds()));
            assertEquals(List.of("hh", "habr", "workaem"), List.copyOf(ready.activeSourceIds()));

            scheduler.setActiveSelection(Set.of("removed", "support", "unknown"), Set.of("habr", "workaem"));
            await(state -> state.activeCategoryIds().equals(Set.of("removed", "support")));
            configure("8h", "data", List.of("qa", "java", "support"), List.of(site("vacario", true),
                    site("hh", true), site("habr", true), site("workaem", false), site("unknown", true)));
            scheduler.refreshNow();
            var refreshed = await(state -> !state.running() && state.lastUpdate() != null);
            assertEquals(List.of("qa", "java", "support"), List.copyOf(refreshed.categoryLabels().keySet()));
            assertEquals(List.of("vacario", "hh", "habr"), List.copyOf(refreshed.sourceLabels().keySet()));
            assertEquals(List.of("qa", "support"), List.copyOf(refreshed.activeCategoryIds()));
            assertEquals(List.of("vacario", "habr"), List.copyOf(refreshed.activeSourceIds()));
            assertEquals(4, queries.size());
            assertEquals(Set.of("vacario:qa", "habr:qa", "vacario:support", "habr:support"), Set.copyOf(queries));
        }
    }

    @Test
    void refreshWithEitherEmptySelectionReloadsConfigWithoutPolling() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)));
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);
            scheduler.setActiveSelection(Set.of(), null);
            await(state -> state.activeCategoryIds().isEmpty());

            configure("8h", "new-data", List.of("java"), List.of(site("hh", true)));
            scheduler.refreshNow();
            var emptyCategories = await(state -> state.status().startsWith("Опрос пропущен"));
            assertEquals(temp.resolve("new-data"), emptyCategories.dataDir());
            assertEquals(Duration.ofHours(8), emptyCategories.interval());
            assertEquals(Set.of("hh"), emptyCategories.activeSourceIds());
            assertFalse(emptyCategories.running());
            assertNotNull(emptyCategories.nextUpdate());
            assertNull(emptyCategories.lastUpdate());
            assertTrue(logs.contains(emptyCategories.status()));

            scheduler.setActiveSelection(null, Set.of());
            await(state -> state.activeSourceIds().isEmpty());
            configure("6h", "new-data", List.of("java"), List.of(site("hh", true)));
            scheduler.refreshNow();
            var emptySources = await(state -> state.interval().equals(Duration.ofHours(6)));
            assertEquals(Set.of("java"), emptySources.activeCategoryIds());
            assertTrue(emptySources.activeSourceIds().isEmpty());
            assertTrue(emptySources.status().contains("источники"));
            assertNull(emptySources.lastUpdate());
            assertTrue(queries.isEmpty());
            assertFalse(logs.contains("Старт цикла опроса"));
        }
    }

    @Test
    void intervalOverrideReplansWhileIdleAndResetUsesReloadedConfig() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)));
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            var initial = await(state -> state.nextUpdate() != null);
            var override = Duration.ofMinutes(30);
            scheduler.setIntervalOverride(override);
            var overridden = await(state -> override.equals(state.intervalOverride()));
            assertEquals(override, overridden.interval());
            assertTrue(overridden.nextUpdate().isBefore(initial.nextUpdate()));
            assertTrue(logs.contains("Автообновление: 30 мин"));
            assertTrue(queries.isEmpty());

            configure("6h", "data", List.of("java"), List.of(site("hh", true)));
            scheduler.refreshNow();
            var refreshed = await(state -> !state.running() && state.lastUpdate() != null);
            assertEquals(override, refreshed.interval());

            scheduler.setIntervalOverride(null);
            var reset = await(state -> state.intervalOverride() == null);
            assertEquals(Duration.ofHours(6), reset.interval());
            assertTrue(reset.nextUpdate().isAfter(refreshed.nextUpdate()));
            assertTrue(logs.contains("Автообновление: как в конфиге (6 ч)"));
            assertEquals(List.of("hh:java"), queries);
        }
    }

    @Test
    void runningCycleUsesNewOverrideOnlyWhenPlanningNextRunAndRejectsDuplicateRefresh() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        VacancySource blockingSource = (site, query, userAgent) -> {
            queries.add(query);
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Цикл не разблокирован");
            return List.of();
        };
        try (var scheduler = scheduler(Map.of("hh", blockingSource))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);
            scheduler.refreshNow();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var inProgress = await(PollScheduler.State::running);
            assertNull(inProgress.nextUpdate());
            assertNull(inProgress.intervalOverride());

            var override = Duration.ofHours(2);
            scheduler.setIntervalOverride(override);
            assertTrue(logs.contains("Автообновление: 2 ч (после текущего цикла)"));
            scheduler.refreshNow();
            assertTrue(logs.stream().anyMatch(line -> line.contains("повторный запуск пропущен")));
            var beforeRelease = Instant.now();
            release.countDown();
            var finished = await(state -> !state.running() && state.lastUpdate() != null);
            assertEquals(override, finished.intervalOverride());
            assertEquals(override, finished.interval());
            assertFalse(finished.nextUpdate().isBefore(beforeRelease.plus(override)));
            assertEquals(List.of("java"), queries);
        } finally {
            release.countDown();
        }
    }

    @Test
    void channelsDefaultToAllAvailableAndTogglingUpdatesStateWithoutPolling() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)), deliveryNotifications(true, true));
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            assertEquals(Map.of("telegram", "Telegram", "email", "Email"), ready.channelLabels());
            assertEquals(List.of("telegram", "email"), List.copyOf(ready.channelLabels().keySet()));
            assertEquals(List.of("telegram", "email"), List.copyOf(ready.activeChannelIds()));
            assertFalse(ready.running());
            assertNull(ready.lastUpdate());

            scheduler.setActiveChannels(Set.of("email"));
            var onlyEmail = await(state -> state.activeChannelIds().equals(Set.of("email")));
            assertEquals(List.of("telegram", "email"), List.copyOf(onlyEmail.channelLabels().keySet()));
            assertEquals(List.of("email"), List.copyOf(onlyEmail.activeChannelIds()));
            assertTrue(logs.contains("Каналы уведомлений: Email"));

            scheduler.setActiveChannels(Set.of("telegram", "email", "unknown"));
            var knownOnly = await(state -> state.activeChannelIds().equals(Set.of("telegram", "email")));
            assertEquals(List.of("telegram", "email"), List.copyOf(knownOnly.activeChannelIds()));
            assertTrue(logs.contains("Каналы уведомлений: все"));

            scheduler.setActiveChannels(Set.of("unknown"));
            var none = await(state -> state.activeChannelIds().isEmpty());
            assertTrue(none.channelLabels().containsKey("telegram"));
            assertTrue(logs.contains("Каналы уведомлений: нет"));

            scheduler.setActiveChannels(Set.of("telegram"));
            await(state -> state.activeChannelIds().equals(Set.of("telegram")));
            scheduler.setActiveChannels(null);
            var all = await(state -> state.activeChannelIds().equals(Set.of("telegram", "email")));
            assertEquals(List.of("telegram", "email"), List.copyOf(all.activeChannelIds()));

            assertTrue(queries.isEmpty());
            assertNotNull(all.nextUpdate());
            assertFalse(logs.contains("Старт цикла опроса"));
            assertTrue(logs.stream().noneMatch(line -> line.contains("не удалось завершить доставку")
                    || line.contains("доставка выполнена") || line.contains("Цикл завершён")));
        }
    }

    @Test
    void noConfiguredChannelsGiveEmptyLabelsAndSelection() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)));
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            assertTrue(ready.channelLabels().isEmpty());
            assertTrue(ready.activeChannelIds().isEmpty());

            scheduler.setActiveChannels(Set.of("telegram"));
            var toggled = await(state -> state.status().equals("Готово"));
            assertTrue(toggled.channelLabels().isEmpty());
            assertTrue(toggled.activeChannelIds().isEmpty());
            assertTrue(logs.contains("Каналы уведомлений: нет"));
            assertTrue(queries.isEmpty());
            assertFalse(logs.contains("Старт цикла опроса"));
        }
    }

    @Test
    void refreshReloadsChannelsKeepingUncheckedExistingAndCheckingNewOnes() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)), deliveryNotifications(true, false));
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            assertEquals(List.of("telegram"), List.copyOf(ready.channelLabels().keySet()));
            assertEquals(List.of("telegram"), List.copyOf(ready.activeChannelIds()));

            scheduler.setActiveSelection(null, Set.of());
            await(state -> state.activeSourceIds().isEmpty());
            scheduler.setActiveChannels(Set.of());
            await(state -> state.activeChannelIds().isEmpty());

            configure("8h", "data", List.of("java"), List.of(site("hh", true)), deliveryNotifications(true, true));
            scheduler.refreshNow();
            var reloaded = await(state -> state.channelLabels().keySet().equals(Set.of("telegram", "email"))
                    && state.activeChannelIds().equals(Set.of("email")));
            assertEquals(List.of("telegram", "email"), List.copyOf(reloaded.channelLabels().keySet()));
            assertEquals(List.of("email"), List.copyOf(reloaded.activeChannelIds()));
            assertEquals(Duration.ofHours(8), reloaded.interval());
            assertTrue(reloaded.status().startsWith("Опрос пропущен"));
            assertTrue(reloaded.status().contains("источники"));
            assertFalse(reloaded.running());
            assertNotNull(reloaded.nextUpdate());
            assertNull(reloaded.lastUpdate());
            assertTrue(logs.contains(reloaded.status()));
            assertTrue(queries.isEmpty());
            assertFalse(logs.contains("Старт цикла опроса"));

            scheduler.setActiveChannels(Set.of("telegram", "email"));
            await(state -> state.activeChannelIds().equals(Set.of("telegram", "email")));
            configure("8h", "data", List.of("java"), List.of(site("hh", true)), deliveryNotifications(true, false));
            scheduler.refreshNow();
            var removed = await(state -> state.channelLabels().keySet().equals(Set.of("telegram")));
            assertEquals(List.of("telegram"), List.copyOf(removed.activeChannelIds()));
            assertTrue(removed.status().startsWith("Опрос пропущен"));
            assertNull(removed.lastUpdate());
            assertTrue(queries.isEmpty());
        }
    }

    @Test
    void togglingChannelsDoesNotTriggerPollingOrDelivery() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)), deliveryNotifications(true, true));
        VacancySource stub = (site, query, userAgent) -> {
            queries.add(site.type() + ":" + query);
            return List.of(new Vacancy("hh", "1", "Java Developer", "Acme", "100 000 RUB", "Moscow",
                    Instant.parse("2026-01-01T00:00:00Z"), "https://example.test/1", query, "middle", "Java", "java"));
        };
        try (var scheduler = scheduler(Map.of("hh", stub))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);
            scheduler.setActiveChannels(Set.of());
            await(state -> state.activeChannelIds().isEmpty());

            scheduler.refreshNow();
            var polled = await(state -> state.lastUpdate() != null && !state.running());
            assertEquals("Обновлено", polled.status());
            assertEquals(List.of("hh:java"), queries);
            assertEquals(1, polled.vacancies().size());
            assertTrue(polled.vacancies().getFirst().isNew());
            assertTrue(polled.vacancies().getFirst().notifiedChannels().isEmpty());

            int logCount = logs.size();
            scheduler.setActiveChannels(Set.of("telegram"));
            var enabled = await(state -> state.activeChannelIds().equals(Set.of("telegram")));
            assertEquals(List.of("telegram"), List.copyOf(enabled.activeChannelIds()));
            assertEquals(1, queries.size());
            assertEquals(1, enabled.vacancies().size());
            assertTrue(enabled.vacancies().getFirst().isNew());
            assertTrue(enabled.vacancies().getFirst().notifiedChannels().isEmpty());
            assertEquals(polled.lastUpdate(), enabled.lastUpdate());
            assertEquals(List.of("Каналы уведомлений: Telegram"), List.copyOf(logs.subList(logCount, logs.size())));
        }
    }

    @Test
    void brokenLocalYamlKeepsLastValidConfigAndLogsWarning() throws Exception {
        Path config = temp.resolve("config.yaml");
        Path local = temp.resolve("config.local.yaml");
        Files.writeString(config, """
                interval: 12h
                runOnStart: false
                categories:
                  - id: java
                    queries:
                      - {text: java, expandLevels: false}
                sites:
                  - {type: hh, enabled: true, url: "https://example.test/"}
                notifications:
                  windowsToast: false
                storage:
                  dataDir: data
                """);
        Files.writeString(local, """
                polling:
                  concurrency: 2
                """);
        try (var scheduler = new PollScheduler(config, states::add, logs::add,
                new PollEngine(logs::add, Map.of("hh", recordingSource())))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);

            Files.writeString(local, """
                    polling:
                      concurrency: [broken
                    """);
            scheduler.refreshNow();
            var state = await(s -> !s.running() && s.lastUpdate() != null);

            assertEquals(Duration.ofHours(12), state.interval());
            assertEquals(List.of("hh:java"), queries);
            assertTrue(state.status().contains("Проблема с config.yaml"), state.status());
            assertTrue(logs.stream().anyMatch(line -> line.contains("Проблема с config.yaml")), logs.toString());
            assertTrue(logs.stream().noneMatch(line -> line.contains("broken")),
                    "сырой YAML не должен попадать в журнал: " + logs);
        }
    }

    @Test
    void intervalTextOnYamlWritesLocalReloadsConfigClearsOverrideAndReplansWhileIdle() throws Exception {
        Path config = writeYamlConfig("12h");
        Path local = writeLocalPolling();
        String commonBefore = Files.readString(config);
        String localBefore = Files.readString(local);
        try (var scheduler = schedulerFor(config, Map.of("hh", recordingSource()))) {
            scheduler.start();
            var initial = await(state -> state.nextUpdate() != null);
            assertEquals(Duration.ofHours(12), initial.interval());
            assertEquals(Duration.ofHours(12), ConfigLoader.load(config).interval());

            var override = Duration.ofMinutes(30);
            scheduler.setIntervalOverride(override);
            var overridden = await(state -> override.equals(state.intervalOverride()));
            assertEquals(override, overridden.interval());

            var beforeSave = Instant.now();
            scheduler.setIntervalText("1h30m");
            var saved = await(state -> state.intervalOverride() == null
                    && state.status().contains("сохранено в config.local.yaml"));
            assertEquals(Duration.ofMinutes(90), saved.interval());
            assertEquals(temp.resolve("data"), saved.dataDir());
            assertFalse(saved.running());
            assertFalse(saved.nextUpdate().isBefore(beforeSave.plus(Duration.ofMinutes(90))),
                    "таймер должен пересчитаться от нового интервала сразу: " + saved.nextUpdate());
            assertTrue(saved.nextUpdate().isAfter(overridden.nextUpdate()));

            assertTrue(logs.contains("Автообновление: 1 ч 30 мин — сохранено в config.local.yaml"), logs.toString());
            assertEquals(commonBefore, Files.readString(config), "общий config.yaml не должен изменяться");
            String localAfter = Files.readString(local);
            assertFalse(localAfter.equals(localBefore));
            assertTrue(localAfter.contains("1h30m"), localAfter);
            assertTrue(localAfter.contains("concurrency: 2"), "остальные локальные настройки должны сохраниться: " + localAfter);
            assertTrue(localAfter.contains("# Личные настройки"), "комментарии локального конфига должны сохраниться: " + localAfter);
            var reloaded = ConfigLoader.load(config);
            assertEquals(Duration.ofMinutes(90), reloaded.interval());
            assertEquals(2, reloaded.polling().concurrency());
            assertTrue(queries.isEmpty());
            assertFalse(logs.contains("Старт цикла опроса"));
        }
    }

    @Test
    void invalidIntervalTextLeavesOverrideConfigAndTimerUnchanged() throws Exception {
        Path config = writeYamlConfig("12h");
        Path local = writeLocalPolling();
        String commonBefore = Files.readString(config);
        String localBefore = Files.readString(local);
        String message = "Некорректный интервал: используйте, например, 30m, 1h30m или 1d";
        try (var scheduler = schedulerFor(config, Map.of("hh", recordingSource()))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);
            var override = Duration.ofMinutes(30);
            scheduler.setIntervalOverride(override);
            var overridden = await(state -> override.equals(state.intervalOverride()));

            for (String invalid : List.of("", "  ", "abc", "0m", "-5m", "10x")) {
                scheduler.setIntervalText(invalid);
                var state = await(s -> message.equals(s.status()));
                assertEquals(override, state.interval(), "текст: " + invalid);
                assertEquals(override, state.intervalOverride(), "текст: " + invalid);
                assertEquals(overridden.nextUpdate(), state.nextUpdate(), "текст: " + invalid);
                assertFalse(state.running());
            }
            scheduler.setIntervalText(null);
            var afterNull = await(s -> message.equals(s.status()));
            assertEquals(override, afterNull.interval());
            assertEquals(override, afterNull.intervalOverride());
            assertEquals(overridden.nextUpdate(), afterNull.nextUpdate());

            assertTrue(logs.stream().anyMatch(message::equals), logs.toString());
            assertEquals(commonBefore, Files.readString(config));
            assertEquals(localBefore, Files.readString(local));
            assertEquals(Duration.ofHours(12), ConfigLoader.load(config).interval());
            assertTrue(queries.isEmpty());
            assertFalse(logs.contains("Старт цикла опроса"));
        }
    }

    @Test
    void intervalTextRejectsBrokenLocalYamlWithoutRewritingItOrChangingInterval() throws Exception {
        Path config = writeYamlConfig("12h");
        Path local = writeLocalPolling();
        String commonBefore = Files.readString(config);
        String message = "Автообновление: не удалось сохранить или перечитать личный конфиг; текущий интервал не изменён";
        try (var scheduler = schedulerFor(config, Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            assertEquals(Duration.ofHours(12), ready.interval());

            String broken = """
                    # Личные настройки
                    polling:
                      concurrency: [broken
                    """;
            Files.writeString(local, broken);
            scheduler.setIntervalText("45m");
            var state = await(s -> message.equals(s.status()));

            assertEquals(Duration.ofHours(12), state.interval());
            assertNull(state.intervalOverride());
            assertFalse(state.running());
            assertNotNull(state.nextUpdate());
            assertEquals(ready.nextUpdate(), state.nextUpdate(), "неудачная запись не должна перепланировать таймер");
            assertEquals(broken, Files.readString(local), "повреждённый локальный YAML не должен переписываться");
            assertEquals(commonBefore, Files.readString(config));
            assertTrue(logs.contains(message), logs.toString());
            assertTrue(logs.stream().noneMatch(line -> line.contains("[broken")),
                    "сырой YAML не должен попадать в журнал: " + logs);
            assertTrue(queries.isEmpty());
            assertFalse(logs.contains("Старт цикла опроса"));
        }
    }

    @Test
    void intervalTextQueuedDuringCycleIsWrittenAndAppliedAfterInFlightRun() throws Exception {
        Path config = writeYamlConfig("12h");
        Path local = temp.resolve("config.local.yaml");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        VacancySource blockingSource = (site, query, userAgent) -> {
            queries.add(query);
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Цикл не разблокирован");
            return List.of();
        };
        try (var scheduler = schedulerFor(config, Map.of("hh", blockingSource))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);
            scheduler.refreshNow();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            await(PollScheduler.State::running);

            scheduler.setIntervalText("45m");
            assertFalse(Files.exists(local), "запись локального конфига должна ждать завершения текущего цикла");
            assertTrue(logs.stream().noneMatch(line -> line.contains("сохранено в config.local.yaml")), logs.toString());

            var beforeRelease = Instant.now();
            release.countDown();
            var finished = await(s -> !s.running() && s.intervalOverride() == null
                    && Duration.ofMinutes(45).equals(s.interval())
                    && s.status().contains("сохранено в config.local.yaml"));
            assertEquals(Duration.ofMinutes(45), finished.interval());
            assertFalse(finished.nextUpdate().isBefore(beforeRelease.plus(Duration.ofMinutes(45))),
                    "следующий опрос должен планироваться от нового интервала после цикла: " + finished.nextUpdate());
            assertTrue(logs.contains("Автообновление: 45 мин — сохранено в config.local.yaml"), logs.toString());
            assertTrue(Files.exists(local));
            assertTrue(Files.readString(local).contains("45m"));
            assertEquals(Duration.ofMinutes(45), ConfigLoader.load(config).interval());
            assertEquals(List.of("java"), queries);
        } finally {
            release.countDown();
        }
    }

    @Test
    void intervalTextOnLegacyJsonIsInMemoryOnlyAndSurvivesReload() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)));
        Path config = temp.resolve("config.json");
        Path local = temp.resolve("config.local.yaml");
        String jsonBefore = Files.readString(config);
        var override = Duration.ofMinutes(30);
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            var initial = await(state -> state.nextUpdate() != null);
            assertEquals(Duration.ofHours(12), initial.interval());
            assertNull(initial.intervalOverride());

            var beforeSave = Instant.now();
            scheduler.setIntervalText("30m");
            var changed = await(state -> override.equals(state.intervalOverride())
                    && state.status().equals("Автообновление: 30 мин — только до перезапуска (конфиг JSON)"));
            assertEquals(override, changed.interval());
            assertNull(changed.lastUpdate());
            assertFalse(changed.running());
            assertFalse(changed.nextUpdate().isBefore(beforeSave.plus(override)),
                    "таймер должен пересчитаться сразу в памяти: " + changed.nextUpdate());
            assertTrue(logs.contains("Автообновление: 30 мин — только до перезапуска (конфиг JSON)"), logs.toString());
            assertEquals(jsonBefore, Files.readString(config), "config.json не должен переписываться");
            assertFalse(Files.exists(local), "в JSON-режиме config.local.yaml не создаётся");

            scheduler.refreshNow();
            var afterReload = await(state -> !state.running() && state.lastUpdate() != null);
            assertEquals(override, afterReload.interval());
            assertEquals(override, afterReload.intervalOverride());
            assertEquals("Обновлено", afterReload.status());
            assertEquals(jsonBefore, Files.readString(config));
            assertFalse(Files.exists(local));
            assertEquals(List.of("hh:java"), queries);
        }
    }

    @Test
    void runOnStartToggleDoesNotPollAndFalseSurvivesRestart() throws Exception {
        Path config = writeYamlConfig("12h");
        String common = Files.readString(config).replace("runOnStart: false", "runOnStart: true");
        Files.writeString(config, common);
        Path local = writeLocalPolling();
        String localBefore = Files.readString(local) + "runOnStart: 'false' # ручной запуск\n";
        Files.writeString(local, localBefore);

        try (var scheduler = schedulerFor(config, Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            assertFalse(ready.runOnStart());
            assertNull(ready.lastUpdate());
            assertTrue(queries.isEmpty());

            scheduler.setRunOnStart(true);
            var enabled = await(state -> state.status().startsWith("Обновление при старте: включено"));
            assertTrue(enabled.runOnStart());
            assertTrue(ConfigLoader.load(config).runOnStart());
            assertEquals(ready.nextUpdate(), enabled.nextUpdate());
            assertEquals(localBefore.replace("'false'", "'true'"), Files.readString(local));
            assertNull(enabled.lastUpdate());
            assertTrue(queries.isEmpty());

            scheduler.setRunOnStart(false);
            var disabled = await(state -> state.status().startsWith("Обновление при старте: выключено"));
            assertFalse(disabled.runOnStart());
            assertEquals(ready.nextUpdate(), disabled.nextUpdate());
            assertEquals(localBefore, Files.readString(local));
            assertEquals(common, Files.readString(config));
        }

        try (var scheduler = schedulerFor(config, Map.of("hh", recordingSource()))) {
            scheduler.start();
            var restarted = await(state -> state.nextUpdate() != null);
            assertFalse(restarted.runOnStart());
            assertNull(restarted.lastUpdate());
            assertTrue(queries.isEmpty());

            Files.writeString(local, localBefore.replace("'false'", "'true'"));
            scheduler.refreshNow();
            var reloaded = await(state -> !state.running() && state.lastUpdate() != null);
            assertTrue(reloaded.runOnStart());
            assertEquals(List.of("hh:java"), queries);
        }
    }

    @Test
    void runOnStartToggleRollsBackWhenNewDataDirectoryCannotBeLoaded() throws Exception {
        Path config = writeYamlConfig("12h");
        Path local = writeLocalPolling();
        String before = Files.readString(local);
        try (var scheduler = schedulerFor(config, Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);

            Files.createFile(temp.resolve("not-a-directory"));
            String common = Files.readString(config).replace("dataDir: data", "dataDir: not-a-directory");
            Files.writeString(config, common);
            scheduler.setRunOnStart(true);

            var failed = await(state -> state.status().startsWith("Обновление при старте: не удалось"));
            assertFalse(failed.runOnStart());
            assertEquals(ready.dataDir(), failed.dataDir());
            assertEquals(ready.nextUpdate(), failed.nextUpdate());
            assertEquals(before, Files.readString(local));
            assertEquals(common, Files.readString(config));
            assertTrue(queries.isEmpty());
        }
    }

    @Test
    void runOnStartToggleWaitsForCurrentCycleAndInstallsReloadedConfigWithoutPollingAgain() throws Exception {
        Path config = writeYamlConfig("12h");
        Path local = temp.resolve("config.local.yaml");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        VacancySource blockingSource = (site, query, userAgent) -> {
            queries.add(query);
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Цикл не разблокирован");
            return List.of();
        };
        try (var scheduler = schedulerFor(config, Map.of("hh", blockingSource))) {
            scheduler.start();
            await(state -> state.nextUpdate() != null);
            scheduler.refreshNow();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            await(PollScheduler.State::running);

            writeYamlConfig("8h");
            scheduler.setRunOnStart(true);
            assertFalse(Files.exists(local));
            release.countDown();

            var finished = await(state -> !state.running() && state.lastUpdate() != null);
            assertFalse(finished.runOnStart());
            assertEquals(Duration.ofHours(12), finished.interval());
            var saved = await(state -> state.status().startsWith("Обновление при старте: включено"));
            assertTrue(saved.runOnStart());
            assertEquals(Duration.ofHours(8), saved.interval());
            assertEquals(finished.lastUpdate(), saved.lastUpdate());
            assertTrue(saved.nextUpdate().isBefore(finished.nextUpdate()));
            assertEquals("runOnStart: true\n", Files.readString(local));
            assertEquals(List.of("java"), queries);
        } finally {
            release.countDown();
        }
    }

    @Test
    void runOnStartToggleRejectsLegacyJsonWithoutChangingStateOrFiles() throws Exception {
        configure("12h", "data", List.of("java"), List.of(site("hh", true)));
        Path config = temp.resolve("config.json");
        String before = Files.readString(config);
        try (var scheduler = scheduler(Map.of("hh", recordingSource()))) {
            scheduler.start();
            var ready = await(state -> state.nextUpdate() != null);
            scheduler.setRunOnStart(true);

            var rejected = await(state -> state.status().startsWith("Обновление при старте:"));
            assertTrue(rejected.status().contains("только для YAML"));
            assertFalse(rejected.runOnStart());
            assertEquals(ready.nextUpdate(), rejected.nextUpdate());
            assertEquals(before, Files.readString(config));
            assertFalse(Files.exists(temp.resolve("config.local.yaml")));
            assertTrue(queries.isEmpty());
        }
    }

    private Path writeYamlConfig(String interval) throws IOException {
        Path config = temp.resolve("config.yaml");
        Files.writeString(config, """
                # Общий конфиг с комментариями.
                interval: %s   # плановый интервал
                runOnStart: false
                categories:
                  - id: java
                    queries:
                      - text: java
                        expandLevels: false
                sites:
                  - {type: hh, enabled: true, url: "https://example.test/"}
                notifications:
                  windowsToast: false
                storage:
                  dataDir: data
                """.formatted(interval));
        return config;
    }

    private Path writeLocalPolling() throws IOException {
        Path local = temp.resolve("config.local.yaml");
        Files.writeString(local, """
                # Личные настройки
                polling:
                  concurrency: 2
                """);
        return local;
    }

    private PollScheduler schedulerFor(Path config, Map<String, VacancySource> sources) {
        return new PollScheduler(config, states::add, logs::add, new PollEngine(logs::add, sources));
    }

    private PollScheduler scheduler(Map<String, VacancySource> sources) {
        return new PollScheduler(temp.resolve("config.json"), states::add, logs::add,
                new PollEngine(logs::add, sources));
    }

    private PollScheduler.State await(Predicate<PollScheduler.State> condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        var seen = new ArrayList<PollScheduler.State>();
        for (long remaining; (remaining = deadline - System.nanoTime()) > 0; ) {
            var state = states.poll(remaining, TimeUnit.NANOSECONDS);
            if (state == null) break;
            if (condition.test(state)) return state;
            seen.add(state);
        }
        throw new AssertionError("Ожидаемое состояние не опубликовано: " + seen + "; журнал: " + logs);
    }

    private VacancySource recordingSource() {
        return (AppConfig.Site site, String query, String userAgent) -> {
            queries.add(site.type() + ":" + query);
            return List.of();
        };
    }

    private void configure(String interval, String dataDir, List<String> categories, List<String> sites)
            throws IOException {
        configure(interval, dataDir, categories, sites, "\"notifications\":{\"windowsToast\":false}");
    }

    private void configure(String interval, String dataDir, List<String> categories, List<String> sites,
                           String notificationsJson) throws IOException {
        var categoryJson = categories.stream()
                .map(id -> """
                        {"id":"%s","queries":[{"text":"%s","expandLevels":false}]}""".formatted(id, id))
                .toList();
        Files.writeString(temp.resolve("config.json"), """
                {"interval":"%s","runOnStart":false,"categories":[%s],"sites":[%s],
                 %s,"storage":{"dataDir":"%s"}}
                """.formatted(interval, String.join(",", categoryJson), String.join(",", sites),
                notificationsJson, dataDir));
    }

    private static String deliveryNotifications(boolean telegram, boolean email) {
        String telegramJson = telegram
                ? """
                  {"enabled":true,"botToken":"123456:test-token","chatIds":["1001"],
                   "apiBase":"https://api.telegram.org","timeoutSeconds":10}"""
                : "{\"enabled\":false}";
        String emailJson = email
                ? """
                  {"enabled":true,"smtpHost":"smtp.example.test","smtpPort":587,"security":"starttls",
                   "username":"user","password":"secret","from":"from@example.test","to":["to@example.test"],
                   "subjectPrefix":"JobWatcher","timeoutSeconds":10}"""
                : "{\"enabled\":false}";
        return """
                "notifications":{"windowsToast":false,
                 "delivery":{"batchSize":5,"telegram":%s,"email":%s}}""".formatted(telegramJson, emailJson);
    }

    private static String site(String type, boolean enabled) {
        return """
                {"type":"%s","enabled":%s,"url":"https://example.test/"}""".formatted(type, enabled);
    }
}
