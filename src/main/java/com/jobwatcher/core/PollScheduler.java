package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.config.LocalIntervalWriter;
import com.jobwatcher.model.StoredVacancy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class PollScheduler implements AutoCloseable {
    private static final String RUN_ON_START_STATUS = "Обновление при старте: ";
    private static final String THEME_STATUS = "Тема оформления: ";
    private final Path configPath;
    private final Consumer<State> update;
    private final Consumer<String> log;
    private final PollEngine engine;
    private final ScheduledExecutorService executor = newExecutor();
    private volatile boolean closed;
    private volatile PollEngine.Cancellation activeCycle;
    // Установка конфига, выбор, override и таймер защищены монитором планировщика.
    private AppConfig config;
    private Selection categories = new Selection(null, null);
    private Selection sources = new Selection(null, null);
    private Selection channels = new Selection(null, null);
    private Duration intervalOverride;
    private String themeOverride;
    private ScheduledFuture<?> timer;
    private long timerGeneration;
    private Instant nextUpdate;
    // История и статус принадлежат потоку планировщика.
    private List<StoredVacancy> vacancies = List.of();
    private Instant lastUpdate;
    private String status = "Готово";

    public PollScheduler(Path configPath, Consumer<State> update, Consumer<String> log) {
        this(configPath, update, log, new PollEngine(log));
    }

    PollScheduler(Path configPath, Consumer<State> update, Consumer<String> log, PollEngine engine) {
        this.configPath = configPath;
        this.update = update;
        this.log = log;
        this.engine = engine;
    }

    private static ScheduledExecutorService newExecutor() {
        var executor = new ScheduledThreadPoolExecutor(1, r -> {
            var thread = new Thread(r, "jobwatcher-poll");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    public void start() { submit(this::initialize); }

    private void initialize() {
        try {
            boolean missing = Files.notExists(configPath);
            String warning = reload();
            vacancies = PollEngine.store(config).load();
            var cycle = !missing && config.runOnStart() ? reserveRun() : null;
            if (cycle != null) {
                cycle(cycle, false, warning);
            } else {
                scheduleIfIdle();
                emit(warning != null ? warning : config.categories().isEmpty()
                        ? "Нет категорий — добавьте categories в config.local.yaml" : "Готово");
            }
        } catch (IOException | RuntimeException ex) {
            if (closed) return;
            error("Не удалось загрузить сохранённые данные", ex);
            scheduleIfIdle();
            emit("Ошибка загрузки: " + ex.getMessage());
        }
    }

    public void refreshNow() {
        if (closed) return;
        var cycle = reserveRun();
        if (cycle == null) {
            if (!closed) log.accept("Опрос уже выполняется; повторный запуск пропущен");
            return;
        }
        submit(() -> cycle(cycle, true, null));
    }

    /** Запрашивает отмену цикла без ожидания. Возвращает false, если отменять уже нечего или началась запись. */
    public synchronized boolean cancelCurrent() {
        return !closed && activeCycle != null && activeCycle.cancel();
    }

    public void setActiveSelection(Set<String> categories, Set<String> sources) {
        String selection;
        synchronized (this) {
            if (closed) return;
            this.categories = this.categories.select(categories);
            this.sources = this.sources.select(sources);
            selection = "Категории опроса: " + this.categories.describe()
                    + "; источники: " + this.sources.describe();
        }
        log.accept(selection);
        submit(() -> emit(status));
    }

    public void setActiveChannels(Set<String> ids) {
        String selection;
        synchronized (this) {
            if (closed) return;
            channels = channels.select(ids);
            selection = channels.describe();
        }
        log.accept("Каналы уведомлений: " + selection);
        submit(() -> emit(status));
    }

    public void setIntervalOverride(Duration override) {
        boolean replan;
        boolean duringRun;
        Duration configInterval;
        synchronized (this) {
            if (closed) return;
            if (override != null) {
                if (override.isZero() || override.isNegative()) {
                    throw new IllegalArgumentException("Интервал должен быть больше нуля");
                }
                override.toMillis();
            }
            if (Objects.equals(intervalOverride, override)) return;
            intervalOverride = override;
            duringRun = activeCycle != null;
            configInterval = config == null ? null : config.interval();
            replan = !duringRun && configInterval != null;
            if (replan) schedule();
        }
        String selection = override == null
                ? "как в конфиге" + (configInterval == null ? "" : " (" + formatInterval(configInterval) + ")")
                : formatInterval(override);
        log.accept("Автообновление: " + selection + (duringRun ? " (после текущего цикла)" : ""));
        if (replan) submit(() -> emit(status));
    }

    public void setIntervalText(String text) {
        // Запись и загрузка конфига выполняются тем же потоком, что и опрос.
        submit(() -> applyIntervalText(text));
    }

    private void applyIntervalText(String text) {
        if (closed) return;
        Duration requested;
        try {
            requested = ConfigLoader.parseInterval(text == null ? "" : text, null);
        } catch (IllegalArgumentException ex) {
            logAndEmit("Некорректный интервал: используйте, например, 30m, 1h30m или 1d");
            return;
        }
        if (!ConfigLoader.isYaml(configPath)) {
            synchronized (this) {
                intervalOverride = requested;
                scheduleIfIdle();
            }
            logAndEmit("Автообновление: " + formatInterval(requested) + " — только до перезапуска (конфиг JSON)");
            return;
        }
        try {
            // Сначала проверяем текущие настройки; не редактируем заведомо повреждённый YAML.
            ConfigLoader.load(configPath);
            LocalIntervalWriter.write(configPath, text);
            AppConfig loaded = ConfigLoader.load(configPath);
            List<StoredVacancy> reloaded = config == null || !loaded.dataDir().equals(config.dataDir())
                    ? PollEngine.store(loaded).load() : vacancies;
            installConfig(loaded);
            vacancies = reloaded;
            synchronized (this) {
                intervalOverride = null;
                scheduleIfIdle();
            }
            logAndEmit("Автообновление: " + formatInterval(loaded.interval()) + " — сохранено в config.local.yaml");
        } catch (IOException | RuntimeException ex) {
            logAndEmit("Автообновление: не удалось сохранить или перечитать личный конфиг; текущий интервал не изменён");
        }
    }

    /** Сохраняет настройку следующего запуска приложения. Конфиг JSON не изменяется. */
    public void setRunOnStart(boolean enabled) {
        submit(() -> applyRunOnStart(enabled));
    }

    private void applyRunOnStart(boolean enabled) {
        if (closed) return;
        if (!ConfigLoader.isYaml(configPath)) {
            logAndEmit(RUN_ON_START_STATUS + "изменение доступно только для YAML-конфига; JSON не изменён");
            return;
        }

        RunOnStartChange change;
        try {
            if (Files.notExists(configPath)) throw new IOException("Общий YAML-конфиг не найден");
            ConfigLoader.load(configPath);
            change = LocalIntervalWriter.writeRunOnStart(configPath, enabled, () -> {
                AppConfig loaded = ConfigLoader.load(configPath);
                if (loaded.runOnStart() != enabled) throw new IOException("Не применилось значение runOnStart");
                var stored = config == null || !loaded.dataDir().equals(config.dataDir())
                        ? PollEngine.store(loaded).load() : vacancies;
                return new RunOnStartChange(prepareConfig(loaded), stored);
            });
        } catch (LocalIntervalWriter.RollbackException ex) {
            logAndEmit(RUN_ON_START_STATUS + "текущая настройка не изменена; не удалось восстановить config.local.yaml");
            return;
        } catch (IOException | RuntimeException ex) {
            logAndEmit(RUN_ON_START_STATUS + "не удалось сохранить или перечитать личный конфиг; текущая настройка не изменена");
            return;
        }

        synchronized (this) {
            if (closed) return;
            Duration previous = config == null ? null : effectiveInterval();
            applyConfig(change.config());
            vacancies = change.vacancies();
            if (timer == null || !effectiveInterval().equals(previous)) scheduleIfIdle();
        }
        change.config().warnings().forEach(log);
        logAndEmit(RUN_ON_START_STATUS + (enabled ? "включено" : "выключено") + " — сохранено в config.local.yaml");
    }

    private record RunOnStartChange(PendingConfig config, List<StoredVacancy> vacancies) { }

    /** Публикует выбранную тему в State даже при невозможности сохранить её. Опрос не запускается. */
    public void setTheme(String theme) {
        submit(() -> applyTheme(theme));
    }

    private void applyTheme(String theme) {
        if (closed) return;
        try {
            AppConfig.UiSettings.validateTheme(theme);
        } catch (IllegalArgumentException ex) {
            String current;
            synchronized (this) {
                current = effectiveUiSettings().theme();
            }
            logAndEmit(THEME_STATUS + current + " — ожидается light, gray или oled; тема не изменена");
            return;
        }
        synchronized (this) {
            if (closed) return;
            themeOverride = theme;
        }

        if (!ConfigLoader.isYaml(configPath)) {
            logAndEmit(THEME_STATUS + theme + " — только до перезапуска (конфиг JSON)");
            return;
        }

        try {
            if (Files.notExists(configPath)) throw new IOException("Общий YAML-конфиг не найден");
            LocalIntervalWriter.writeTheme(configPath, theme, () -> {
                var loaded = ConfigLoader.load(configPath);
                if (!theme.equals(loaded.ui().theme())) throw new IOException("Не применилось значение ui.theme");
                return null;
            });
        } catch (LocalIntervalWriter.RollbackException ex) {
            logAndEmit(THEME_STATUS + theme + " — только до перезапуска; не удалось восстановить config.local.yaml");
            return;
        } catch (IOException | RuntimeException ex) {
            logAndEmit(THEME_STATUS + theme + " — только до перезапуска; не удалось сохранить в config.local.yaml");
            return;
        }

        synchronized (this) {
            if (closed) return;
            // Проверка записи не должна применять посторонние правки конфига или менять таймер.
            if (config != null) config = config.withTheme(theme);
            themeOverride = null;
        }
        logAndEmit(THEME_STATUS + theme + " — сохранено в config.local.yaml");
    }

    private void logAndEmit(String message) {
        log.accept(message);
        emit(message);
    }

    private static String formatInterval(Duration interval) {
        long hours = interval.toHours();
        int minutes = interval.toMinutesPart();
        int seconds = interval.toSecondsPart();
        var parts = new java.util.StringJoiner(" ");
        if (hours > 0) parts.add(hours + " ч");
        if (minutes > 0) parts.add(minutes + " мин");
        if (seconds > 0 || parts.length() == 0) parts.add(seconds + " с");
        return parts.toString();
    }

    public void markViewed(Path expectedDataDir, Collection<String> keys) {
        setViewed(expectedDataDir, keys, true);
    }

    public void setViewed(Path expectedDataDir, Collection<String> keys, boolean viewed) {
        if (activeCycle != null) return;
        Set<String> selectedKeys = Set.copyOf(keys);
        if (selectedKeys.isEmpty()) return;
        submit(() -> {
            if (config == null || activeCycle != null || !config.dataDir().equals(expectedDataDir)) return;
            try {
                var result = PollEngine.store(config).setViewed(selectedKeys, viewed);
                vacancies = result.vacancies();
                String status = (viewed ? "Отмечено просмотренными: " : "Отмечено непросмотренными: ")
                        + result.markedCount();
                log.accept(status);
                if (result.csvWarning() != null) log.accept(result.csvWarning());
                emit(result.csvWarning() == null ? status : status + ". CSV не обновлён");
            } catch (IOException | RuntimeException ex) {
                error("Не удалось отметить вакансии", ex);
                emit("Ошибка сохранения: " + ex.getMessage());
            }
        });
    }

    private void cycle(PollEngine.Cancellation cancellation, boolean reloadBeforePoll, String startupWarning) {
        synchronized (this) {
            cancelTimer();
            nextUpdate = null;
        }
        String status = "Готово";
        try {
            if (closed) return;
            cancellation.check();
            Path previousDir = config == null ? null : config.dataDir();
            String warning = reloadBeforePoll ? reload() : startupWarning;
            if (reloadBeforePoll && !config.dataDir().equals(previousDir)) {
                vacancies = List.of();
                vacancies = PollEngine.store(config).load();
            }
            Set<String> cycleCategories;
            Set<String> cycleSources;
            Set<String> cycleChannels;
            synchronized (this) {
                if (closed) return;
                cycleCategories = categories.active();
                cycleSources = sources.active();
                cycleChannels = channels.active();
            }
            cancellation.check();
            if (cycleCategories.isEmpty() || cycleSources.isEmpty()) {
                String reason = cycleCategories.isEmpty()
                        ? (cycleSources.isEmpty() ? "категории и источники" : "категории") : "источники";
                status = "Опрос пропущен: не выбраны " + reason;
                log.accept(status);
                if (warning != null) status += ". " + warning;
                return;
            }
            emit(warning == null ? "Выполняется опрос…" : warning + " Опрос по сохранённым настройкам…");
            if (closed) return;
            var result = engine.poll(config, cycleCategories, cycleSources, cycleChannels, cancellation);
            vacancies = result.saved().vacancies();
            lastUpdate = Instant.now();
            status = result.failed() == 0 ? "Обновлено" : "Обновлено, ошибок запросов: " + result.failed();
            if (result.saved().csvWarning() != null) status += ". CSV не обновлён";
            if (warning != null) status += ". " + warning;
        } catch (InterruptedException ex) {
            status = "Опрос прерван";
        } catch (IOException | RuntimeException ex) {
            if (!cancellation.isCancelled()) error("Сбой цикла", ex);
            status = "Ошибка: " + ex.getMessage();
        } finally {
            State finished;
            boolean stopped;
            synchronized (this) {
                stopped = cancellation.isCancelled();
                activeCycle = null;
                scheduleIfIdle();
                finished = snapshot(stopped ? "Поиск остановлен" : status);
            }
            if (stopped && !closed) log.accept("Поиск остановлен пользователем");
            if (finished != null) update.accept(finished);
        }
    }

    private String reload() throws IOException {
        try {
            if (config != null && Files.notExists(configPath)) {
                throw new IOException("Файл исчез: " + configPath);
            }
            installConfig(ConfigLoader.load(configPath));
            return null;
        } catch (IOException | RuntimeException ex) {
            if (config == null) {
                installConfig(ConfigLoader.defaults(configPath));
            }
            String warning = "Проблема с " + configPath.getFileName() + ": " + ex.getMessage();
            log.accept(warning);
            return warning;
        }
    }

    private void installConfig(AppConfig loaded) {
        var pending = prepareConfig(loaded);
        synchronized (this) {
            applyConfig(pending);
        }
        pending.warnings().forEach(log);
    }

    private PendingConfig prepareConfig(AppConfig loaded) {
        var categoryLabels = loaded.categoryLabels();
        var sourceLabels = engine.sourceLabels(loaded);
        var delivery = loaded.notifications().delivery();
        var warnings = new ArrayList<>(loaded.loadWarnings());
        warnings.addAll(delivery.warnings());
        return new PendingConfig(loaded, categoryLabels, sourceLabels, delivery.channelLabels(), warnings);
    }

    private void applyConfig(PendingConfig pending) {
        categories = categories.reload(pending.categories());
        sources = sources.reload(pending.sources());
        channels = channels.reload(pending.channels());
        config = pending.config();
    }

    private record PendingConfig(AppConfig config, Map<String, String> categories, Map<String, String> sources,
                                 Map<String, String> channels, List<String> warnings) { }

    private synchronized PollEngine.Cancellation reserveRun() {
        if (closed || activeCycle != null) return null;
        activeCycle = new PollEngine.Cancellation();
        return activeCycle;
    }

    private synchronized void scheduleIfIdle() {
        if (!closed && activeCycle == null && config != null) schedule();
    }

    private void schedule() {
        cancelTimer();
        long generation = timerGeneration;
        Duration delay = effectiveInterval();
        nextUpdate = Instant.now().plus(delay);
        timer = executor.schedule(() -> {
            PollEngine.Cancellation cycle;
            synchronized (this) {
                if (generation != timerGeneration) return;
                cycle = reserveRun();
            }
            if (cycle != null) cycle(cycle, true, null);
        }, Math.max(1, delay.toMillis()), TimeUnit.MILLISECONDS);
    }

    private void cancelTimer() {
        timerGeneration++;
        if (timer != null) timer.cancel(false);
        timer = null;
    }

    private Duration effectiveInterval() {
        return intervalOverride == null ? config.interval() : intervalOverride;
    }

    private AppConfig.UiSettings effectiveUiSettings() {
        var ui = config == null ? AppConfig.UiSettings.defaults() : config.ui();
        return themeOverride == null ? ui : ui.withTheme(themeOverride);
    }

    private void submit(Runnable task) {
        if (closed) return;
        try { executor.execute(task); }
        catch (RejectedExecutionException ex) { if (!closed) throw ex; }
    }

    private void emit(String status) {
        State state;
        synchronized (this) {
            state = snapshot(status);
        }
        if (state != null) update.accept(state);
    }

    private State snapshot(String status) {
        this.status = status;
        if (closed || config == null) return null;
        return new State(effectiveInterval(), lastUpdate, nextUpdate, config.dataDir(), vacancies, status,
                activeCycle != null, categories.labels(), categories.active(), sources.labels(), sources.active(),
                intervalOverride, effectiveUiSettings(), channels.labels(), channels.active(), config.runOnStart(),
                config.levelWords());
    }

    private void error(String context, Exception ex) { log.accept(context + ": " + ex); }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            cancelTimer();
        }
        executor.shutdownNow();
        Thread.ofPlatform().name("jobwatcher-shutdown").start(() -> {
            try {
                while (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    log.accept("Ожидание завершения фонового опроса или записи истории");
                }
            }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            engine.close();
        });
    }

    public record State(Duration interval, Instant lastUpdate, Instant nextUpdate, Path dataDir,
                        List<StoredVacancy> vacancies, String status, boolean running,
                        Map<String, String> categoryLabels, Set<String> activeCategoryIds,
                        Map<String, String> sourceLabels, Set<String> activeSourceIds, Duration intervalOverride,
                        AppConfig.UiSettings uiSettings, Map<String, String> channelLabels,
                         Set<String> activeChannelIds, boolean runOnStart, List<String> levelWords) { }

    private record Selection(Map<String, String> labels, Set<String> active) {
        Selection select(Set<String> requested) {
            if (labels == null) return new Selection(null, requested == null ? null : Set.copyOf(requested));
            return new Selection(labels, orderedActive(labels, id -> requested == null || requested.contains(id)));
        }

        Selection reload(Map<String, String> newLabels) {
            if (labels == null) return new Selection(newLabels, null).select(active);
            return new Selection(newLabels, orderedActive(newLabels, id -> !labels.containsKey(id) || active.contains(id)));
        }

        private static Set<String> orderedActive(Map<String, String> labels, Predicate<String> checked) {
            var result = new LinkedHashSet<String>();
            labels.keySet().stream().filter(checked).forEach(result::add);
            return Collections.unmodifiableSet(result);
        }

        String describe() {
            if (active == null) return "все";
            if (active.isEmpty()) return "нет";
            if (labels == null) return String.join(", ", active);
            if (active.size() == labels.size()) return "все";
            return active.stream().map(labels::get).collect(Collectors.joining(", "));
        }
    }
}
