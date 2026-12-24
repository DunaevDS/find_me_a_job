package com.jobwatcher.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class ConfigLoader {
    private static final Set<String> SUPPORTED_TYPES = Set.of("hh", "habr", "trudvsem", "zarplata", "superjob",
            "gorodrabot", "hirehi", "dreamjob", "workaem", "vacario");
    private static final String DEFAULT_RESOURCE = "/default-config.json";
    private static final Pattern INTERVAL = Pattern.compile("([0-9]+)([smhd])");
    private static final String USER_AGENT = "JobWatcher/1.0 (job-watcher@users.noreply.github.com)";
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ConfigLoader() { }

    public static ObjectMapper mapper() { return MAPPER.copy(); }

    public static Path resolve(Path explicit) {
        if (explicit != null) return absolute(explicit);
        String property = System.getProperty("jobwatcher.config");
        if (property != null && !property.isBlank()) return absolute(Path.of(property));
        Path local = absolute(Path.of("config.json"));
        if (Files.exists(local)) return local;
        try {
            Path code = Path.of(ConfigLoader.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(code)) {
                Path beside = code.resolveSibling("config.json");
                if (Files.exists(beside)) return beside;
            }
        } catch (Exception ignored) {
            // В режиме IDE конфиг создаётся в рабочей папке.
        }
        return local;
    }

    public static AppConfig load(Path path) throws IOException {
        path = absolute(path);
        if (Files.notExists(path)) {
            Files.createDirectories(path.getParent());
            try (var stream = ConfigLoader.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                if (stream == null) throw new IOException("Отсутствует встроенный пример config.json");
                Files.copy(stream, path);
            }
            throw new IOException("Создан пример конфига: " + path + ". Проверьте настройки и повторите запуск или нажмите «Refresh».");
        }
        try (var stream = Files.newInputStream(path)) {
            return convert(MAPPER.readValue(stream, RawConfig.class), path);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректный конфиг: " + ex.getMessage(), ex);
        }
    }

    public static AppConfig defaults(Path path) throws IOException {
        try (var stream = ConfigLoader.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (stream == null) throw new IOException("Отсутствует встроенный пример config.json");
            return convert(MAPPER.readValue(stream, RawConfig.class), absolute(path));
        }
    }

    public static Duration parseInterval(String interval, Long minutes) {
        try {
            if (interval == null) {
                if (minutes == null) return Duration.ofHours(12);
                if (minutes <= 0) throw new IllegalArgumentException("intervalMinutes должен быть больше нуля");
                return bounded(Duration.ofMinutes(minutes));
            }
            var matcher = INTERVAL.matcher(interval.strip().toLowerCase(Locale.ROOT));
            if (!matcher.matches()) throw new IllegalArgumentException("interval: ожидается положительное число с суффиксом s/m/h/d");
            long value = Long.parseLong(matcher.group(1));
            if (value == 0) throw new IllegalArgumentException("interval должен быть больше нуля");
            return bounded(switch (matcher.group(2)) {
                case "s" -> Duration.ofSeconds(value);
                case "m" -> Duration.ofMinutes(value);
                case "h" -> Duration.ofHours(value);
                default -> Duration.ofDays(value);
            });
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new IllegalArgumentException("Слишком большой interval", ex);
        }
    }

    private static Duration bounded(Duration duration) {
        duration.toMillis();
        return duration;
    }

    private static AppConfig convert(RawConfig raw, Path path) {
        if (raw == null) throw new IllegalArgumentException("ожидается объект JSON");
        var ids = new java.util.HashSet<String>();
        List<AppConfig.Category> categories = list(raw.categories()).stream().map(category -> {
            String id = category.id();
            if (id == null || !id.matches("[A-Za-z0-9]+") || !ids.add(id)) {
                throw new IllegalArgumentException("categories[].id должен быть уникальным и содержать только латиницу и цифры: " + id);
            }
            var categoryQueries = validatedQueries(category.queries());
            if (categoryQueries.isEmpty()) throw new IllegalArgumentException("categories[" + id + "].queries пуст");
            return new AppConfig.Category(id, blankDefault(category.label(), id).strip(), categoryQueries,
                    list(category.includeKeywords()), list(category.excludeKeywords()));
        }).toList();
        List<AppConfig.Query> queries = categories.isEmpty() ? validatedQueries(raw.queries()) : List.of();
        List<AppConfig.Site> sites = list(raw.sites()).stream().map(site -> {
            if (site.type() == null || site.type().isBlank()) throw new IllegalArgumentException("sites[].type пуст");
            String type = site.type().strip().toLowerCase(Locale.ROOT);
            String url = site.url();
            if (on(site.enabled()) && SUPPORTED_TYPES.contains(type)) {
                URI uri = URI.create(url == null ? "" : url);
                if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                    throw new IllegalArgumentException("sites[].url: ожидается HTTP(S) URL для " + type);
                }
            }
            if (on(site.enabled()) && type.equals("trudvsem") && (site.region() == null || site.region().isBlank())) {
                throw new IllegalArgumentException("sites[].region обязателен для trudvsem");
            }
            Integer timeout = site.timeoutSeconds();
            if (timeout != null && (timeout < 5 || timeout > 300)) {
                throw new IllegalArgumentException("sites[].timeoutSeconds должен быть в диапазоне 5–300");
            }
            int pages = site.maxPages() == null ? 2 : site.maxPages();
            if (pages < 1 || pages > 50) throw new IllegalArgumentException("sites[].maxPages должен быть в диапазоне 1–50");
            if (site.areaId() != null && site.areaId() <= 0) throw new IllegalArgumentException("sites[].areaId должен быть больше нуля");
            return new AppConfig.Site(type, on(site.enabled()), url, site.area(), site.areaId(), pages,
                    site.region() == null ? null : site.region().strip(), site.city() == null ? null : site.city().strip(),
                    timeout, path.getParent().resolve("sources"), site.maxPages() != null);
        }).toList();
        RawFilters filters = raw.filters();
        String dir = raw.storage() == null ? null : raw.storage().dataDir();
        Path dataDir = path.getParent().resolve(blankDefault(dir, "data")).normalize();
        var notices = notificationSettings(raw.notifications());
        return new AppConfig(parseInterval(raw.interval(), raw.intervalMinutes()), on(raw.runOnStart()), queries,
                raw.levelWords() == null ? defaultLevelWords() : list(raw.levelWords()), sites,
                filters == null ? new AppConfig.Filters(List.of(), List.of(), List.of()) : new AppConfig.Filters(
                        list(filters.includeKeywords()), list(filters.excludeKeywords()), list(filters.excludeCompanies())),
                notices.windowsToast(), blankDefault(raw.userAgent(), USER_AGENT), dataDir, categories,
                httpSettings(raw.http()), new AppConfig.PollingSettings(bounded("polling.concurrency",
                raw.polling() == null ? null : raw.polling().concurrency(), 4, 1, 64)), uiSettings(raw.ui()), notices);
    }

    private static List<String> defaultLevelWords() {
        return DefaultLevelWords.VALUE;
    }

    private static final class DefaultLevelWords {
        private static final List<String> VALUE = load();
        private static List<String> load() {
            try (var stream = ConfigLoader.class.getResourceAsStream(DEFAULT_RESOURCE)) {
                if (stream != null) return List.copyOf(list(MAPPER.readValue(stream, RawConfig.class).levelWords()));
            } catch (IOException ex) {
                throw new IllegalStateException("Не удалось прочитать встроенный конфиг", ex);
            }
            return List.of("junior", "middle", "senior", "lead");
        }
    }

    private static AppConfig.HttpSettings httpSettings(RawHttp raw) {
        var defaults = AppConfig.HttpSettings.defaults();
        if (raw == null) return defaults;
        String browser = blankDefault(raw.browserUserAgent(), defaults.browserUserAgent());
        if (browser.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("http.browserUserAgent содержит управляющий символ");
        }
        return new AppConfig.HttpSettings(
                bounded("http.defaultTimeoutSeconds", raw.defaultTimeoutSeconds(), defaults.defaultTimeoutSeconds(), 5, 300),
                browser, bounded("http.retries", raw.retries(), defaults.retries(), 0, 10),
                bounded("http.retryDelayMs", raw.retryDelayMs(), defaults.retryDelayMs(), 0, 60_000),
                bounded("http.maxResponseBytes", raw.maxResponseBytes(), defaults.maxResponseBytes(), 1, 128 * 1024 * 1024),
                bounded("http.hhApiPauseSeconds", raw.hhApiPauseSeconds(), defaults.hhApiPauseSeconds(), 1, 86_400));
    }

    private static AppConfig.UiSettings uiSettings(RawUi raw) {
        var defaults = AppConfig.UiSettings.defaults();
        if (raw == null) return defaults;
        var intervals = raw.intervalOptionsMinutes() == null ? defaults.intervalOptionsMinutes()
                : list(raw.intervalOptionsMinutes()).stream().distinct().toList();
        if (intervals.stream().anyMatch(minutes -> minutes <= 0)) {
            throw new IllegalArgumentException("ui.intervalOptionsMinutes: минуты должны быть положительными");
        }
        return new AppConfig.UiSettings(intervals, bounded("ui.logMaxLines", raw.logMaxLines(), defaults.logMaxLines(), 1, 10_000),
                bounded("ui.windowWidth", raw.windowWidth(), defaults.windowWidth(), 400, 4000),
                bounded("ui.windowHeight", raw.windowHeight(), defaults.windowHeight(), 400, 4000));
    }

    private static AppConfig.NotificationSettings notificationSettings(RawNotifications raw) {
        if (raw == null) return new AppConfig.NotificationSettings(true, 8, 3, 200);
        return new AppConfig.NotificationSettings(on(raw.windowsToast()),
                bounded("notifications.toastTimeoutSeconds", raw.toastTimeoutSeconds(), 8, 1, 300),
                bounded("notifications.maxToastTitles", raw.maxToastTitles(), 3, 1, 50),
                bounded("notifications.toastMaxLength", raw.toastMaxLength(), 200, 1, 4000));
    }

    private static int bounded(String field, Integer value, int fallback, int min, int max) {
        if (value == null) return fallback;
        if (value < min || value > max) throw new IllegalArgumentException(field + ": ожидается " + min + ".." + max);
        return value;
    }

    private static List<AppConfig.Query> validatedQueries(List<AppConfig.Query> queries) {
        return list(queries).stream().map(query -> {
            if (query.text() == null || query.text().isBlank()) throw new IllegalArgumentException("queries[].text пуст");
            return query;
        }).toList();
    }

    private static String blankDefault(String value, String fallback) { return value == null || value.isBlank() ? fallback : value; }
    private static boolean on(Boolean value) { return value == null || value; }
    private static Path absolute(Path path) { return path.toAbsolutePath().normalize(); }
    private static <T> List<T> list(List<T> value) {
        if (value == null) return List.of();
        if (value.stream().anyMatch(java.util.Objects::isNull)) throw new IllegalArgumentException("массив содержит null");
        return value;
    }

    private record RawConfig(String interval, Long intervalMinutes, Boolean runOnStart, List<AppConfig.Query> queries,
                             List<String> levelWords, List<RawSite> sites, RawFilters filters,
                              RawNotifications notifications, String userAgent, RawStorage storage,
                              List<RawCategory> categories, RawHttp http, RawPolling polling, RawUi ui) { }
    private record RawCategory(String id, String label, List<AppConfig.Query> queries,
                               List<String> includeKeywords, List<String> excludeKeywords) { }
    private record RawSite(String type, Boolean enabled, String url, String area, Integer areaId, Integer maxPages,
                           String region, String city, Integer timeoutSeconds) { }
    private record RawFilters(List<String> includeKeywords, List<String> excludeKeywords, List<String> excludeCompanies) { }
    private record RawHttp(Integer defaultTimeoutSeconds, String browserUserAgent, Integer retries, Integer retryDelayMs,
                           Integer maxResponseBytes, Integer hhApiPauseSeconds) { }
    private record RawPolling(Integer concurrency) { }
    private record RawUi(List<Integer> intervalOptionsMinutes, Integer logMaxLines, Integer windowWidth, Integer windowHeight) { }
    private record RawNotifications(Boolean windowsToast, Integer toastTimeoutSeconds, Integer maxToastTitles, Integer toastMaxLength) { }
    private record RawStorage(String dataDir) { }
}
