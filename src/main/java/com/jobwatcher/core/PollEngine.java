package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import com.jobwatcher.notify.WindowsToastNotifier;
import com.jobwatcher.notify.NotificationDispatcher;
import com.jobwatcher.source.DreamjobSource;
import com.jobwatcher.source.GorodrabotSource;
import com.jobwatcher.source.HabrSource;
import com.jobwatcher.source.HhSource;
import com.jobwatcher.source.HireHiSource;
import com.jobwatcher.source.LinkedinSource;
import com.jobwatcher.source.CompaniesSource;
import com.jobwatcher.source.SuperjobSource;
import com.jobwatcher.source.TrudvsemSource;
import com.jobwatcher.source.VacancySource;
import com.jobwatcher.source.ZarplataSource;
import com.jobwatcher.source.WorkaemSource;
import com.jobwatcher.source.VacarioSource;
import com.jobwatcher.store.VacancyStore;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class PollEngine implements AutoCloseable {
    private final Consumer<String> log;
    private final WindowsToastNotifier notifier;
    private final NotificationDispatcher dispatcher;
    private final Map<String, VacancySource> sourceOverrides;
    private HttpClient client;
    private HttpClient guestClient;
    private Map<String, VacancySource> sources = Map.of();
    private AppConfig.HttpSettings httpSettings;
    private volatile boolean closed;
    private volatile Thread pollingThread;

    public PollEngine(Consumer<String> log) {
        this(log, null);
    }

    PollEngine(Consumer<String> log, Map<String, VacancySource> sourceOverrides) {
        this.log = line -> { synchronized (log) { log.accept(line); } };
        notifier = new WindowsToastNotifier(this.log);
        dispatcher = new NotificationDispatcher(this.log);
        this.sourceOverrides = sourceOverrides == null ? null : Map.copyOf(sourceOverrides);
    }

    private synchronized Map<String, VacancySource> sources(AppConfig.HttpSettings settings) {
        if (closed) throw new IllegalStateException("Движок опроса закрыт");
        if (sourceOverrides != null) return sourceOverrides;
        if (settings.equals(httpSettings)) return sources;
        if (client != null) client.shutdownNow();
        if (guestClient != null) guestClient.shutdownNow();
        Duration connectTimeout = Duration.ofSeconds(settings.defaultTimeoutSeconds());
        client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        guestClient = HttpClient.newBuilder().connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        sources = Map.ofEntries(Map.entry("hh", new HhSource(client, log, settings)), Map.entry("habr", new HabrSource(client, log, settings)),
                Map.entry("trudvsem", new TrudvsemSource(client, log, settings)), Map.entry("zarplata", new ZarplataSource(client, log, settings)),
                Map.entry("superjob", new SuperjobSource(client, log, settings)), Map.entry("gorodrabot", new GorodrabotSource(client, log, settings)),
                Map.entry("hirehi", new HireHiSource(client, log, settings)), Map.entry("dreamjob", new DreamjobSource(client, log, settings)),
                Map.entry("workaem", new WorkaemSource(client, log, settings)), Map.entry("vacario", new VacarioSource(client, log, settings)),
                Map.entry("linkedin", new LinkedinSource(guestClient, log, settings)),
                Map.entry("companies", new CompaniesSource(client, log, settings)));
        httpSettings = settings;
        return sources;
    }

    public Result poll(AppConfig config) throws IOException, InterruptedException {
        return poll(config, null, null);
    }

    public Result poll(AppConfig config, Collection<String> activeCategoryIds) throws IOException, InterruptedException {
        return poll(config, activeCategoryIds, null);
    }

    public Result poll(AppConfig config, Collection<String> activeCategoryIds, Collection<String> activeSourceIds)
            throws IOException, InterruptedException {
        return poll(config, activeCategoryIds, activeSourceIds, null);
    }

    public Result poll(AppConfig config, Collection<String> activeCategoryIds, Collection<String> activeSourceIds,
                       Collection<String> activeChannelIds) throws IOException, InterruptedException {
        return poll(config, activeCategoryIds, activeSourceIds, activeChannelIds, new Cancellation());
    }

    Result poll(AppConfig config, Collection<String> activeCategoryIds, Collection<String> activeSourceIds,
                Collection<String> activeChannelIds, Cancellation cancellation) throws IOException, InterruptedException {
        synchronized (this) {
            if (closed || pollingThread != null) throw new IllegalStateException("Опрос недоступен");
            pollingThread = Thread.currentThread();
        }
        try {
            return pollCycle(config, activeCategoryIds, activeSourceIds, activeChannelIds, cancellation);
        } finally {
            synchronized (this) { pollingThread = null; }
        }
    }

    private Result pollCycle(AppConfig config, Collection<String> activeCategoryIds, Collection<String> activeSourceIds,
                             Collection<String> activeChannelIds, Cancellation cancellation)
            throws IOException, InterruptedException {
        Map<String, VacancySource> adapters;
        synchronized (this) {
            cancellation.check();
            if (closed) throw new InterruptedException();
            adapters = sources(config.http());
        }
        if (activeChannelIds == null) {
            config.loadWarnings().forEach(log);
            config.notifications().delivery().warnings().forEach(log);
        }
        log.accept("Старт цикла опроса");
        var found = new LinkedHashMap<String, Vacancy>();
        var updates = new ArrayList<Vacancy>();
        var sourceTotals = new LinkedHashMap<String, Integer>();
        int succeeded = 0;
        int failed = 0;
        var knownSites = config.sites().stream().filter(AppConfig.Site::enabled).filter(site -> {
            if (adapters.containsKey(site.type())) return true;
            log.accept("Неизвестный тип источника: " + site.type() + "; пропуск");
            return false;
        }).filter(site -> activeSourceIds == null || activeSourceIds.contains(site.type())).toList();
        var categories = config.categories().stream()
                .filter(category -> activeCategoryIds == null || activeCategoryIds.contains(category.id())).toList();
        if (categories.isEmpty() || knownSites.isEmpty()) {
            log.accept(categories.isEmpty() ? "Категории не выбраны" : "Источники не выбраны");
            var history = store(config).load();
            cancellation.beginCommit();
            return new Result(List.of(), new VacancyStore.MergeResult(history, List.of()), 0, Map.of());
        }
        var categoryTotals = new LinkedHashMap<String, Integer>();
        var tasks = new ArrayList<PollTask>();
        var hostLimits = new HashMap<String, Integer>();
        for (var site : knownSites) {
            int limit = site.maxParallel() == null ? config.polling().maxPerHost() : site.maxParallel();
            hostLimits.merge(hostKey(site), limit, Math::max);
        }
        var hostPermits = new HashMap<String, Semaphore>();
        hostLimits.forEach((host, limit) -> hostPermits.put(host, new Semaphore(limit)));
        for (var category : categories) {
            cancellation.check();
            categoryTotals.put(category.id(), 0);
            var queries = QueryExpander.expand(category.queries(), config.levelWords());
            for (var site : knownSites) {
                sourceTotals.putIfAbsent(site.type(), 0);
                var permits = hostPermits.get(hostKey(site));
                for (String query : queries) {
                    tasks.add(new PollTask(category, site, query, permits));
                }
            }
        }
        var results = executeTasks(tasks, adapters, config, cancellation);
        for (int i = 0; i < tasks.size(); i++) {
            cancellation.check();
            var task = tasks.get(i);
            var result = results[i];
            if (!result.success()) { failed++; continue; }
            succeeded++;
            for (var vacancy : result.vacancies()) {
                var first = found.putIfAbsent(vacancy.key(), vacancy);
                if (first == null) {
                    sourceTotals.merge(task.site().type(), 1, Integer::sum);
                    categoryTotals.merge(task.category().id(), 1, Integer::sum);
                }
                if (first == null || first.category().equals(vacancy.category())) updates.add(vacancy);
            }
        }
        if (closed) throw new InterruptedException();
        if (succeeded == 0 && failed > 0) throw new IOException("Не удалось опросить ни одного источника");
        var vacancies = List.copyOf(found.values());
        cancellation.beginCommit();
        var saved = store(config).merge(updates, Instant.now());
        if (saved.csvWarning() != null) log.accept(saved.csvWarning());
        log.accept("Цикл завершён: уникальных " + vacancies.size() + ", новых " + saved.newlyFound().size()
                + ", в истории " + saved.vacancies().size() + ", ошибок запросов " + failed);
        if (config.windowsToast() && !saved.newlyFound().isEmpty()) notifier.notifyNew(saved.newlyFound(), config.notifications());
        saved = dispatcher.deliver(config, store(config), saved, activeChannelIds);
        log.accept("Уникальных по категориям: " + categoryTotals);
        return new Result(vacancies, saved, failed, Collections.unmodifiableMap(sourceTotals));
    }

    private TaskResult[] executeTasks(List<PollTask> tasks, Map<String, VacancySource> adapters, AppConfig config,
                                      Cancellation cancellation)
            throws IOException, InterruptedException {
        var globalPermits = new Semaphore(config.polling().concurrency());
        var cancelled = new AtomicBoolean();
        var results = new TaskResult[tasks.size()];
        var futures = new ArrayList<Future<IndexedResult>>(tasks.size());
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var completions = new ExecutorCompletionService<IndexedResult>(executor);
        try {
            for (int i = 0; i < tasks.size(); i++) {
                cancellation.check();
                if (closed) throw new InterruptedException();
                int index = i;
                var task = tasks.get(i);
                futures.add(completions.submit(() -> new IndexedResult(index,
                        executeTask(task, adapters, config, globalPermits, cancelled, cancellation))));
            }
            // Получаем завершения сразу, но объединяем результаты в порядке конфигурации.
            cancellation.startWaiting();
            try {
                for (int i = 0; i < futures.size(); i++) {
                    try {
                        var completed = completions.take().get();
                        results[completed.index()] = completed.result();
                    } catch (ExecutionException ex) {
                        if (ex.getCause() instanceof InterruptedException ie) throw ie;
                        if (ex.getCause() instanceof Error error) throw error;
                        throw new IOException("Сбой задачи опроса", ex.getCause());
                    }
                }
            } finally {
                cancellation.stopWaiting();
            }
            return results;
        } finally {
            cancelled.set(true);
            futures.forEach(future -> future.cancel(true));
            // Не ждём бесконечно адаптер, который проигнорировал прерывание; рабочие потоки виртуальные.
            executor.shutdownNow();
        }
    }

    private static String hostKey(AppConfig.Site site) {
        if (site.url() != null) {
            try {
                String host = URI.create(site.url()).getHost();
                if (host != null) {
                    host = host.toLowerCase(Locale.ROOT);
                    return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
                }
            } catch (IllegalArgumentException ignored) {
                // Для программно созданной конфигурации без валидного URL ограничиваем по типу источника.
            }
        }
        return "source:" + site.type().toLowerCase(Locale.ROOT);
    }

    private TaskResult executeTask(PollTask task, Map<String, VacancySource> adapters, AppConfig config,
                                    Semaphore globalPermits, AtomicBoolean cancelled, Cancellation cancellation)
            throws InterruptedException {
        // Очередь одного хоста не занимает permits, доступные другим хостам.
        task.hostPermits().acquire();
        try {
            globalPermits.acquire();
            try {
                cancellation.check();
                if (cancelled.get() || closed) throw new InterruptedException();
                return search(task, adapters, config);
            } finally {
                globalPermits.release();
            }
        } finally {
            task.hostPermits().release();
        }
    }

    private TaskResult search(PollTask task, Map<String, VacancySource> adapters, AppConfig config)
            throws InterruptedException {
        String prefix = "[" + task.category().id() + "][" + task.site().type() + "] ";
        try {
            log.accept(prefix + "Запрос: " + task.query());
            var results = adapters.get(task.site().type()).search(task.site(), task.query(), config.userAgent());
            var passed = results.stream().filter(v -> VacancyFilter.matches(v, task.category(), config.filters().excludeCompanies()))
                    .map(v -> v.withCategory(task.category().id())).toList();
            log.accept(prefix + "«" + task.query() + "»: найдено " + results.size() + ", после фильтров " + passed.size());
            if ("companies".equals(task.site().type())) {
                var totals = new LinkedHashMap<String, Long>();
                for (var vacancy : results) totals.putIfAbsent(companyId(vacancy), 0L);
                for (var vacancy : passed) totals.merge(companyId(vacancy), 1L, Long::sum);
                totals.forEach((id, count) -> log.accept("[" + task.category().id() + "][companies:" + id
                        + "] «" + task.query() + "»: после фильтров " + count));
            }
            return new TaskResult(true, passed);
        } catch (IOException | RuntimeException ex) {
            log.accept(prefix + "Ошибка: " + ex);
            return new TaskResult(false, List.of());
        }
    }

    private static String companyId(Vacancy vacancy) {
        String id = vacancy.externalId();
        int separator = id.indexOf(':');
        return separator > 0 ? id.substring(0, separator) : "unknown";
    }

    private record PollTask(AppConfig.Category category, AppConfig.Site site, String query, Semaphore hostPermits) { }
    private record IndexedResult(int index, TaskResult result) { }
    private record TaskResult(boolean success, List<Vacancy> vacancies) { }

    static final class Cancellation {
        private volatile boolean cancelled;
        private boolean committing;
        private Thread waiter;

        synchronized boolean cancel() {
            if (cancelled || committing) return false;
            cancelled = true;
            // Прерываем только ожидание результатов: оно отменит Future задач, а HTTP-транспорт отменит обмен.
            if (waiter != null) waiter.interrupt();
            return true;
        }

        boolean isCancelled() { return cancelled; }

        void check() throws InterruptedException {
            if (Thread.interrupted() || cancelled) throw new InterruptedException();
        }

        synchronized void startWaiting() throws InterruptedException {
            check();
            waiter = Thread.currentThread();
        }

        synchronized void stopWaiting() {
            waiter = null;
            if (cancelled) Thread.interrupted();
        }

        synchronized void beginCommit() throws InterruptedException {
            check();
            committing = true;
        }
    }

    static VacancyStore store(AppConfig config) {
        String defaultCategory = config.categories().isEmpty() ? "java" : config.categories().getFirst().id();
        return new VacancyStore(config.dataDir(), defaultCategory, config.categoryLabels());
    }

    Map<String, String> sourceLabels(AppConfig config) {
        var adapters = sources(config.http());
        var labels = new LinkedHashMap<String, String>();
        for (var site : config.sites()) {
            String type = site.type();
            if (!site.enabled() || !adapters.containsKey(type)) continue;
            if ("companies".equals(type)) {
                labels.putIfAbsent(type, "Компании (карьерные сайты)");
                continue;
            }
            String host = site.url() == null ? null : URI.create(site.url()).getHost();
            labels.putIfAbsent(type, host == null || host.equalsIgnoreCase(type) ? type : type + " (" + host + ")");
        }
        return Collections.unmodifiableMap(labels);
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            if (pollingThread != null && pollingThread != Thread.currentThread()) pollingThread.interrupt();
            if (client != null) client.shutdownNow();
            if (guestClient != null) guestClient.shutdownNow();
        }
        notifier.close();
    }

    public record Result(List<Vacancy> found, VacancyStore.MergeResult saved, int failed, Map<String, Integer> sourceTotals) { }
}
