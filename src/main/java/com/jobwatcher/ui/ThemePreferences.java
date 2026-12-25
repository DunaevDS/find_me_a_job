package com.jobwatcher.ui;

import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.config.LocalIntervalWriter;
import com.jobwatcher.config.TablePreferences;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class ThemePreferences implements AutoCloseable {
    private final Path config;
    private final Consumer<String> log;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("jobwatcher-ui-preferences").factory());
    private final LinkedHashMap<String, Write> pending = new LinkedHashMap<>();
    private boolean scheduled;
    private boolean closed;

    ThemePreferences(Path config, Consumer<String> log) {
        this.config = config;
        this.log = log;
    }

    void save(String theme) {
        enqueue("Тема оформления", () -> LocalIntervalWriter.writeTheme(config, theme));
    }

    void saveHiddenColumns(Collection<String> ids) {
        var value = TablePreferences.normalizeHidden(ids);
        enqueue("Видимость колонок", () -> LocalIntervalWriter.writeHiddenColumns(config, value));
    }

    void saveLevelFilter(Collection<String> ids) {
        var value = TablePreferences.normalizeLevels(ids);
        enqueue("Фильтр по уровню", () -> LocalIntervalWriter.writeLevelFilter(config, value));
    }

    void saveCompanyFilter(Collection<String> names) {
        var value = TablePreferences.normalizeCompanies(names);
        enqueue("Фильтр по компаниям", () -> LocalIntervalWriter.writeCompanyFilter(config, value));
    }

    private synchronized void enqueue(String description, Write write) {
        if (closed) return;
        pending.put(description, write);
        if (!scheduled) {
            scheduled = true;
            worker.execute(this::drain);
        }
    }

    private void drain() {
        while (true) {
            String description;
            Write write;
            synchronized (this) {
                if (pending.isEmpty()) {
                    scheduled = false;
                    return;
                }
                var iterator = pending.entrySet().iterator();
                var entry = iterator.next();
                description = entry.getKey();
                write = entry.getValue();
                iterator.remove();
            }
            try {
                if (ConfigLoader.isYaml(config)) write.apply();
                else log.accept(description + ": сохранение доступно только для YAML; настройка действует до закрытия окна");
            } catch (IOException | RuntimeException ex) {
                log.accept(description + ": не удалось сохранить config.local.yaml; настройка действует до закрытия окна");
            }
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        worker.shutdown();
        // Не блокируем JavaFX; даём записи закончиться при завершении JVM.
        if (scheduled) Thread.ofPlatform().name("jobwatcher-ui-preferences-shutdown").start(() -> {
            try {
                if (!worker.awaitTermination(3, TimeUnit.SECONDS)) worker.shutdownNow();
            } catch (InterruptedException ex) {
                worker.shutdownNow();
                Thread.currentThread().interrupt();
            }
        });
    }

    boolean awaitTermination(long time, TimeUnit unit) throws InterruptedException {
        return worker.awaitTermination(time, unit);
    }

    @FunctionalInterface
    private interface Write { void apply() throws IOException; }
}
