package com.jobwatcher.notify;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.store.VacancyStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

public final class NotificationDispatcher {
    private final Consumer<String> log;
    private final Function<AppConfig.DeliverySettings, List<NotificationChannel>> channels;

    public NotificationDispatcher(Consumer<String> log) {
        this(log, NotificationDispatcher::configuredChannels);
    }

    NotificationDispatcher(Consumer<String> log, Function<AppConfig.DeliverySettings, List<NotificationChannel>> channels) {
        this.log = Objects.requireNonNull(log);
        this.channels = Objects.requireNonNull(channels);
    }

    private static List<NotificationChannel> configuredChannels(AppConfig.DeliverySettings settings) {
        var result = new ArrayList<NotificationChannel>(2);
        var available = settings.channelLabels();
        if (available.containsKey("telegram")) result.add(new TelegramChannel(settings.telegram()));
        if (available.containsKey("email")) result.add(new EmailChannel(settings.email()));
        return result;
    }

    public VacancyStore.MergeResult deliver(AppConfig config, VacancyStore store, VacancyStore.MergeResult merged,
                                            Collection<String> activeIds) throws InterruptedException {
        var settings = config.notifications().delivery();
        var available = settings.channelLabels();
        if (available.isEmpty() || (activeIds != null && activeIds.isEmpty())) return merged;
        var current = merged.vacancies();
        String warning = merged.csvWarning();
        for (var channel : channels.apply(settings)) {
            if (Thread.interrupted()) throw new InterruptedException();
            String id = channel.id();
            String label = available.get(id);
            if (label == null || (activeIds != null && !activeIds.contains(id))) continue;
            var pending = current.stream().filter(StoredVacancy::isNew)
                    .filter(item -> !item.notifiedChannels().contains(id)).toList();
            if (pending.isEmpty()) continue;
            try {
                channel.send(pending, settings.batchSize(), config.categoryLabels(), log);
            } catch (IOException | RuntimeException ex) {
                // Текст исключений транспорта может содержать URL с токеном или данные SMTP.
                String detail = ex instanceof SafeDeliveryException ? ex.getMessage() : "не удалось завершить доставку";
                log.accept(label + ": " + detail + "; неподтверждённые вакансии будут повторены");
                continue;
            }
            try {
                var marked = store.markNotified(pending.stream().map(item -> item.vacancy().key()).toList(), id);
                current = marked.vacancies();
                if (marked.csvWarning() != null) {
                    warning = marked.csvWarning();
                    log.accept(warning);
                }
            } catch (IOException | RuntimeException ex) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                log.accept(label + ": доставка выполнена, но отметку не удалось сохранить; возможен повтор");
            }
        }
        return new VacancyStore.MergeResult(current, merged.newlyFound(), warning);
    }
}
