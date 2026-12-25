package com.jobwatcher.notify;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.model.Vacancy;
import com.jobwatcher.store.VacancyStore;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationDispatcherTest {
    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");
    private static final String TELEGRAM_LABEL = "Telegram";
    private static final String EMAIL_LABEL = "Email";

    @TempDir
    Path temp;

    private final List<String> logs = new ArrayList<>();

    @Test
    void deliversOnlyNewVacanciesWithConfiguredBatchAndCategoryLabels() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer"), vacancy("2", "Viewed Developer")), NOW);
        var viewed = store.markViewedWithResult(Set.of("hh:2"));
        var afterViewed = new VacancyStore.MergeResult(viewed.vacancies(), merged.newlyFound(), viewed.csvWarning());
        var telegram = new FakeChannel("telegram");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram));

        var result = dispatcher.deliver(config(7, true, false), store, afterViewed, null);

        assertEquals(1, telegram.deliveries.size());
        assertEquals(List.of("hh:1"), keys(telegram.deliveries.getFirst()));
        assertEquals(7, telegram.batchSizes.getFirst());
        assertEquals(Map.of("java", "Java-разработка"), telegram.labels.getFirst());
        assertEquals(Set.of("telegram"), result.vacancies().get(0).notifiedChannels());
        assertTrue(result.vacancies().get(0).isNew());
        assertFalse(result.vacancies().get(1).isNew());
        assertTrue(result.vacancies().get(1).notifiedChannels().isEmpty());
        assertEquals(merged.newlyFound(), result.newlyFound());
        assertEquals(afterViewed.csvWarning(), result.csvWarning());
        assertEquals(result.vacancies(), store.load());
        assertTrue(logs.isEmpty());
    }

    @Test
    void doesNotSendOrMarkWhenAllVacanciesAreAlreadyViewed() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var viewed = store.markViewedWithResult(Set.of("hh:1"));
        var afterViewed = new VacancyStore.MergeResult(viewed.vacancies(), merged.newlyFound(), viewed.csvWarning());
        var telegram = new FakeChannel("telegram");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram));

        var result = dispatcher.deliver(config(true, false), store, afterViewed, null);

        assertTrue(telegram.deliveries.isEmpty());
        assertEquals(afterViewed.vacancies(), result.vacancies());
        assertEquals(afterViewed.vacancies(), store.load());
        assertTrue(logs.isEmpty());
    }

    @Test
    void activeIdsSelectConfiguredChannelsAndNullSelectsAllAvailable() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        var unknown = new FakeChannel("unknown");
        var deliveredSettings = new ArrayList<AppConfig.DeliverySettings>();
        var dispatcher = new NotificationDispatcher(logs::add, settings -> {
            deliveredSettings.add(settings);
            return List.of(telegram, email, unknown);
        });
        var config = config(true, true);

        var onlyEmail = dispatcher.deliver(config, store, merged, Set.of("email"));

        assertEquals(List.of(config.notifications().delivery()), deliveredSettings);
        assertTrue(telegram.deliveries.isEmpty());
        assertTrue(unknown.deliveries.isEmpty());
        assertEquals(List.of("hh:1"), keys(email.deliveries.getFirst()));
        assertEquals(Set.of("email"), onlyEmail.vacancies().getFirst().notifiedChannels());

        var second = store.merge(List.of(vacancy("2", "Second Developer")), NOW);
        var all = dispatcher.deliver(config, store, second, null);

        assertEquals(1, telegram.deliveries.size());
        assertEquals(List.of("hh:1", "hh:2"), keys(telegram.deliveries.getFirst()));
        assertEquals(2, email.deliveries.size());
        assertEquals(List.of("hh:2"), keys(email.deliveries.getLast()));
        assertTrue(unknown.deliveries.isEmpty());
        assertTrue(all.vacancies().stream().allMatch(item ->
                item.notifiedChannels().containsAll(Set.of("telegram", "email"))));
    }

    @Test
    void unavailableChannelReturnedByFactoryIsSkipped() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        var unknown = new FakeChannel("unknown");
        var dispatcher = new NotificationDispatcher(logs::add,
                settings -> List.of(telegram, email, unknown));

        var result = dispatcher.deliver(config(true, false), store, merged, null);

        assertEquals(List.of("hh:1"), keys(telegram.deliveries.getFirst()));
        assertTrue(email.deliveries.isEmpty());
        assertTrue(unknown.deliveries.isEmpty());
        assertEquals(Set.of("telegram"), result.vacancies().getFirst().notifiedChannels());
        assertEquals(result.vacancies(), store.load());
    }

    @Test
    void emptyActiveIdsOrNoAvailableChannelsSkipFactoryAndDelivery() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var channel = new FakeChannel("telegram");
        var factoryCalls = new AtomicInteger();
        var dispatcher = new NotificationDispatcher(logs::add, settings -> {
            factoryCalls.incrementAndGet();
            return List.of(channel);
        });

        var emptySelection = dispatcher.deliver(config(true, true), store, merged, Set.of());

        assertEquals(0, factoryCalls.get());
        assertSame(merged, emptySelection);
        assertTrue(channel.deliveries.isEmpty());
        assertTrue(store.load().getFirst().notifiedChannels().isEmpty());

        var noChannels = dispatcher.deliver(config(false, false), store, merged, null);

        assertEquals(0, factoryCalls.get());
        assertSame(merged, noChannels);
        assertTrue(channel.deliveries.isEmpty());
        assertTrue(store.load().getFirst().notifiedChannels().isEmpty());
    }

    @Test
    void marksEachChannelSeparatelyAndDoesNotResendAlreadyMarkedChannels() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer"), vacancy("2", "Second Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram, email));

        var first = dispatcher.deliver(config(true, true), store, merged, null);

        assertEquals(List.of("hh:1", "hh:2"), keys(telegram.deliveries.getFirst()));
        assertEquals(List.of("hh:1", "hh:2"), keys(email.deliveries.getFirst()));
        assertTrue(first.vacancies().stream().allMatch(item ->
                item.notifiedChannels().equals(Set.of("telegram", "email"))));
        assertEquals(first.vacancies(), store.load());

        var second = dispatcher.deliver(config(true, true), store, first, null);

        assertEquals(1, telegram.deliveries.size());
        assertEquals(1, email.deliveries.size());
        assertEquals(first.vacancies(), second.vacancies());
        assertTrue(logs.isEmpty());
    }

    @Test
    void channelReceivesOnlyVacanciesNotYetMarkedForThatChannel() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer"), vacancy("2", "Second Developer")), NOW);
        var markedTelegram = store.markNotified(List.of("hh:1"), "telegram");
        var partiallyMarked = new VacancyStore.MergeResult(markedTelegram.vacancies(), merged.newlyFound(),
                markedTelegram.csvWarning());
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram, email));

        var result = dispatcher.deliver(config(true, true), store, partiallyMarked, null);

        assertEquals(List.of("hh:2"), keys(telegram.deliveries.getFirst()));
        assertEquals(List.of("hh:1", "hh:2"), keys(email.deliveries.getFirst()));
        assertEquals(Set.of("telegram", "email"), result.vacancies().get(0).notifiedChannels());
        assertEquals(Set.of("telegram", "email"), result.vacancies().get(1).notifiedChannels());
        assertEquals(result.vacancies(), store.load());
    }

    @Test
    void partiallyFailedChannelIsRetriedWhileSuccessfulChannelIsNotResent() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer"), vacancy("2", "Second Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        email.nextFailure = new IOException("второй батч не отправлен: password=smtp-secret-password");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram, email));

        var first = dispatcher.deliver(config(true, true), store, merged, null);

        assertEquals(1, telegram.deliveries.size());
        assertEquals(List.of("hh:1", "hh:2"), keys(telegram.deliveries.getFirst()));
        assertEquals(1, email.deliveries.size());
        assertEquals(List.of("hh:1", "hh:2"), keys(email.deliveries.getFirst()));
        assertTrue(first.vacancies().stream().allMatch(item ->
                item.notifiedChannels().equals(Set.of("telegram"))));
        assertEquals(List.of(EMAIL_LABEL + ": не удалось завершить доставку; "
                + "неподтверждённые вакансии будут повторены"), logs);

        var retry = dispatcher.deliver(config(true, true), store, first, null);

        assertEquals(1, telegram.deliveries.size());
        assertEquals(2, email.deliveries.size());
        assertEquals(List.of("hh:1", "hh:2"), keys(email.deliveries.getLast()));
        assertTrue(retry.vacancies().stream().allMatch(item ->
                item.notifiedChannels().equals(Set.of("telegram", "email"))));
        assertEquals(retry.vacancies(), store.load());
    }

    @Test
    void failureOfFirstChannelDoesNotBlockNextChannel() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        telegram.nextRuntimeFailure = new IllegalStateException("POST https://api.telegram.org/bot123456:tg-secret/sendMessage");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram, email));

        var result = dispatcher.deliver(config(true, true), store, merged, null);

        assertEquals(List.of(TELEGRAM_LABEL + ": не удалось завершить доставку; "
                + "неподтверждённые вакансии будут повторены"), logs);
        assertEquals(1, telegram.deliveries.size());
        assertEquals(1, email.deliveries.size());
        assertEquals(Set.of("email"), result.vacancies().getFirst().notifiedChannels());
        assertEquals(result.vacancies(), store.load());
    }

    @Test
    void transportFailureLogsAreRedacted() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var email = new FakeChannel("email");
        telegram.nextFailure = new IOException("POST https://api.telegram.org/bot123456:tg-secret/sendMessage"
                + "?chat_id=1001 failed");
        email.nextRuntimeFailure = new IllegalStateException("SMTP smtp.example.test rejected user=smtp-user"
                + " password=smtp-secret-password");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram, email));

        var result = dispatcher.deliver(config(true, true), store, merged, null);

        assertEquals(List.of(
                TELEGRAM_LABEL + ": не удалось завершить доставку; неподтверждённые вакансии будут повторены",
                EMAIL_LABEL + ": не удалось завершить доставку; неподтверждённые вакансии будут повторены"), logs);
        String joined = String.join("\n", logs);
        assertFalse(joined.contains("123456"));
        assertFalse(joined.contains("tg-secret"));
        assertFalse(joined.contains("sendMessage"));
        assertFalse(joined.contains("api.telegram.org"));
        assertFalse(joined.contains("smtp-secret-password"));
        assertFalse(joined.contains("smtp-user"));
        assertFalse(joined.contains("smtp.example.test"));
        assertTrue(result.vacancies().getFirst().notifiedChannels().isEmpty());
        assertTrue(store.load().getFirst().notifiedChannels().isEmpty());
    }

    @Test
    void safeDeliveryErrorMessageIsLoggedAsPreparedByChannel() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        telegram.nextFailure = new SafeDeliveryException("Telegram API вернул HTTP 401");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram));

        var result = dispatcher.deliver(config(true, false), store, merged, null);

        assertEquals(List.of(TELEGRAM_LABEL + ": Telegram API вернул HTTP 401; "
                + "неподтверждённые вакансии будут повторены"), logs);
        assertTrue(result.vacancies().getFirst().notifiedChannels().isEmpty());
        assertTrue(store.load().getFirst().notifiedChannels().isEmpty());
    }

    @Test
    void markFailureIsLoggedWithoutPathAndDeliveredItemsStayUnmarked() throws Exception {
        Path blockedDataDir = temp.resolve("blocked-data");
        Files.writeString(blockedDataDir, "не каталог");
        var brokenStore = new VacancyStore(blockedDataDir);
        var item = new StoredVacancy(vacancy("1", "Java Developer"), NOW, NOW, true, Set.of());
        var merged = new VacancyStore.MergeResult(List.of(item), List.of(item.vacancy()), "прежнее предупреждение");
        var telegram = new FakeChannel("telegram");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram));

        var result = dispatcher.deliver(config(true, false), brokenStore, merged, null);

        assertEquals(1, telegram.deliveries.size());
        assertEquals(List.of(TELEGRAM_LABEL + ": доставка выполнена, но отметку не удалось сохранить; "
                + "возможен повтор"), logs);
        assertFalse(logs.getFirst().contains(blockedDataDir.toString()));
        assertTrue(result.vacancies().getFirst().notifiedChannels().isEmpty());
        assertEquals("прежнее предупреждение", result.csvWarning());
    }

    @Test
    void interruptedChannelPropagatesInterruptedExceptionWithoutMarkingOrFailureLog() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        telegram.nextInterrupt = new InterruptedException("остановка");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram));

        assertThrows(InterruptedException.class, () -> dispatcher.deliver(config(true, false), store, merged, null));

        assertEquals(1, telegram.deliveries.size());
        assertTrue(store.load().getFirst().notifiedChannels().isEmpty());
        assertTrue(logs.isEmpty());
    }

    @Test
    void interruptFlagStopsBeforeFirstSendAndClearsFlag() throws Exception {
        var store = store();
        var merged = store.merge(List.of(vacancy("1", "Java Developer")), NOW);
        var telegram = new FakeChannel("telegram");
        var dispatcher = new NotificationDispatcher(logs::add, settings -> List.of(telegram));

        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class,
                    () -> dispatcher.deliver(config(true, false), store, merged, null));

            assertFalse(Thread.currentThread().isInterrupted());
            assertTrue(telegram.deliveries.isEmpty());
            assertTrue(store.load().getFirst().notifiedChannels().isEmpty());
            assertTrue(logs.isEmpty());
        } finally {
            Thread.interrupted();
        }
    }

    private VacancyStore store() {
        return new VacancyStore(temp.resolve("data"));
    }

    private static Vacancy vacancy(String externalId, String title) {
        return new Vacancy("hh", externalId, title, "Acme", "100 000 RUB", "Moscow", NOW,
                "https://example.test/" + externalId, "java", "middle", "Java", "java");
    }

    private static List<String> keys(List<StoredVacancy> items) {
        return items.stream().map(item -> item.vacancy().key()).toList();
    }

    private AppConfig config(boolean telegram, boolean email) {
        return config(5, telegram, email);
    }

    private AppConfig config(int batchSize, boolean telegram, boolean email) {
        var telegramSettings = telegram
                ? new AppConfig.TelegramSettings(true, "123456:tg-secret", List.of("1001"),
                "https://api.telegram.org", 10)
                : AppConfig.TelegramSettings.defaults();
        var emailSettings = email
                ? new AppConfig.EmailSettings(true, "smtp.example.test", 587, "starttls", "smtp-user",
                "smtp-secret-password", "from@example.test", List.of("to@example.test"), "JobWatcher", 10)
                : AppConfig.EmailSettings.defaults();
        var notifications = new AppConfig.NotificationSettings(false, 8, 3, 200,
                new AppConfig.DeliverySettings(batchSize, telegramSettings, emailSettings));
        return new AppConfig(Duration.ofHours(1), false,
                List.of(new AppConfig.Query("java", false)), List.of("middle"),
                List.of(new AppConfig.Site("hh", true, "https://hh.ru/", null, null, 2)),
                new AppConfig.Filters(List.of(), List.of(), List.of()), false, "test-agent",
                temp.resolve("data"),
                List.of(new AppConfig.Category("java", "Java-разработка",
                        List.of(new AppConfig.Query("java", false)), List.of(), List.of())),
                AppConfig.HttpSettings.defaults(), new AppConfig.PollingSettings(1),
                AppConfig.UiSettings.defaults(), notifications);
    }

    private static final class FakeChannel implements NotificationChannel {
        private final String id;
        private final List<List<StoredVacancy>> deliveries = new ArrayList<>();
        private final List<Integer> batchSizes = new ArrayList<>();
        private final List<Map<String, String>> labels = new ArrayList<>();
        private IOException nextFailure;
        private RuntimeException nextRuntimeFailure;
        private InterruptedException nextInterrupt;

        private FakeChannel(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public void send(List<StoredVacancy> items, int batchSize, Map<String, String> categoryLabels,
                         Consumer<String> log) throws IOException, InterruptedException {
            deliveries.add(List.copyOf(items));
            batchSizes.add(batchSize);
            labels.add(Map.copyOf(categoryLabels));
            if (nextInterrupt != null) {
                InterruptedException failure = nextInterrupt;
                nextInterrupt = null;
                throw failure;
            }
            if (nextFailure != null) {
                IOException failure = nextFailure;
                nextFailure = null;
                throw failure;
            }
            if (nextRuntimeFailure != null) {
                RuntimeException failure = nextRuntimeFailure;
                nextRuntimeFailure = null;
                throw failure;
            }
        }
    }
}
