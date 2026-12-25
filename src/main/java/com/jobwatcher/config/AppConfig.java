package com.jobwatcher.config;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public record AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                        List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir,
                        List<Category> categories, HttpSettings http, PollingSettings polling, UiSettings ui,
                        NotificationSettings notifications, List<String> loadWarnings) {
    public AppConfig {
        queries = List.copyOf(queries);
        levelWords = List.copyOf(levelWords);
        sites = List.copyOf(sites);
        loadWarnings = List.copyOf(loadWarnings);
        categories = List.copyOf(categories);
    }

    public AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                     List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir,
                     List<Category> categories, HttpSettings http, PollingSettings polling, UiSettings ui,
                     NotificationSettings notifications) {
        this(interval, runOnStart, queries, levelWords, sites, filters, windowsToast, userAgent, dataDir,
                categories, http, polling, ui, notifications, List.of());
    }

    public AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                     List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir,
                     List<Category> categories) {
        this(interval, runOnStart, queries, levelWords, sites, filters, windowsToast, userAgent, dataDir,
                categories, HttpSettings.defaults(), PollingSettings.defaults(), UiSettings.defaults(),
                new NotificationSettings(windowsToast, 8, 3, 200));
    }

    public AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                     List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir) {
        this(interval, runOnStart, queries, levelWords, sites, filters, windowsToast, userAgent, dataDir,
                List.of(legacyCategory(queries, filters)));
    }

    static Category legacyCategory(List<Query> queries, Filters filters) {
        return new Category("java", "Java", queries, filters.includeKeywords(), filters.excludeKeywords());
    }

    public Map<String, String> categoryLabels() {
        var result = new LinkedHashMap<String, String>();
        categories.forEach(category -> result.put(category.id(), category.label()));
        return Collections.unmodifiableMap(result);
    }

    public AppConfig withTheme(String theme) {
        return new AppConfig(interval, runOnStart, queries, levelWords, sites, filters, windowsToast, userAgent, dataDir,
                categories, http, polling, ui.withTheme(theme), notifications, loadWarnings);
    }

    public record Category(String id, String label, List<Query> queries, List<String> includeKeywords,
                           List<String> excludeKeywords) {
        public Category {
            queries = List.copyOf(queries);
            includeKeywords = List.copyOf(includeKeywords);
            excludeKeywords = List.copyOf(excludeKeywords);
        }
    }

    public record Query(String text, boolean expandLevels) { }

    public record HttpSettings(int defaultTimeoutSeconds, String browserUserAgent, int retries, int retryDelayMs,
                               int maxResponseBytes, int hhApiPauseSeconds) {
        public static HttpSettings defaults() {
            return new HttpSettings(20, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36",
                    0, 500, 20 * 1024 * 1024, 600);
        }
    }

    public record PollingSettings(int concurrency, int maxPerHost) {
        private static final int DEFAULT_CONCURRENCY = 8;
        private static final int DEFAULT_MAX_PER_HOST = 2;

        public PollingSettings {
            if (concurrency < 1 || concurrency > 64) {
                throw new IllegalArgumentException("polling.concurrency: ожидается 1..64");
            }
            if (maxPerHost < 1 || maxPerHost > 16) {
                throw new IllegalArgumentException("polling.maxPerHost: ожидается 1..16");
            }
        }

        public PollingSettings(int concurrency) {
            this(concurrency, DEFAULT_MAX_PER_HOST);
        }

        public static PollingSettings defaults() {
            return new PollingSettings(DEFAULT_CONCURRENCY);
        }
    }

    public record UiSettings(List<Integer> intervalOptionsMinutes, int logMaxLines, int windowWidth, int windowHeight,
                              List<String> intervalPresets, String theme, List<String> hiddenColumns,
                              List<String> levelFilter, List<String> companyFilter) {
        public static final String DEFAULT_THEME = "light";

        public UiSettings {
            intervalOptionsMinutes = List.copyOf(intervalOptionsMinutes);
            intervalPresets = List.copyOf(intervalPresets);
            validateTheme(theme);
            hiddenColumns = TablePreferences.normalizeHidden(hiddenColumns);
            levelFilter = TablePreferences.normalizeLevels(levelFilter);
            companyFilter = TablePreferences.normalizeCompanies(companyFilter);
        }

        public UiSettings(List<Integer> intervalOptionsMinutes, int logMaxLines, int windowWidth, int windowHeight,
                          List<String> intervalPresets, String theme, List<String> hiddenColumns,
                          List<String> levelFilter) {
            this(intervalOptionsMinutes, logMaxLines, windowWidth, windowHeight, intervalPresets, theme, hiddenColumns,
                    levelFilter, List.of());
        }

        public UiSettings(List<Integer> intervalOptionsMinutes, int logMaxLines, int windowWidth, int windowHeight,
                          List<String> intervalPresets, String theme) {
            this(intervalOptionsMinutes, logMaxLines, windowWidth, windowHeight, intervalPresets, theme, List.of(), List.of());
        }

        public UiSettings(List<Integer> intervalOptionsMinutes, int logMaxLines, int windowWidth, int windowHeight,
                          List<String> intervalPresets) {
            this(intervalOptionsMinutes, logMaxLines, windowWidth, windowHeight, intervalPresets, DEFAULT_THEME);
        }

        public UiSettings(List<Integer> intervalOptionsMinutes, int logMaxLines, int windowWidth, int windowHeight) {
            this(intervalOptionsMinutes, logMaxLines, windowWidth, windowHeight,
                    intervalOptionsMinutes.stream().map(minutes -> minutes + "m").toList());
        }

        public static UiSettings defaults() {
            return new UiSettings(List.of(60, 120, 180, 360, 720, 1440), 200, 1200, 750,
                    List.of("1h", "2h", "3h", "6h", "12h", "24h"));
        }

        public UiSettings withTheme(String theme) {
            return this.theme.equals(theme) ? this
                    : new UiSettings(intervalOptionsMinutes, logMaxLines, windowWidth, windowHeight, intervalPresets,
                            theme, hiddenColumns, levelFilter, companyFilter);
        }

        public static void validateTheme(String theme) {
            if (!"light".equals(theme) && !"gray".equals(theme) && !"oled".equals(theme)) {
                throw new IllegalArgumentException("ui.theme: ожидается light, gray или oled");
            }
        }
    }

    public record NotificationSettings(boolean windowsToast, int toastTimeoutSeconds, int maxToastTitles,
                                       int toastMaxLength, DeliverySettings delivery) {
        public NotificationSettings {
            if (delivery == null) delivery = DeliverySettings.defaults();
        }

        public NotificationSettings(boolean windowsToast, int toastTimeoutSeconds, int maxToastTitles, int toastMaxLength) {
            this(windowsToast, toastTimeoutSeconds, maxToastTitles, toastMaxLength, DeliverySettings.defaults());
        }
    }

    public record DeliverySettings(int batchSize, TelegramSettings telegram, EmailSettings email) {
        public DeliverySettings {
            if (telegram == null) telegram = TelegramSettings.defaults();
            if (email == null) email = EmailSettings.defaults();
        }

        public static DeliverySettings defaults() {
            return new DeliverySettings(20, TelegramSettings.defaults(), EmailSettings.defaults());
        }

        public Map<String, String> channelLabels() {
            var labels = new LinkedHashMap<String, String>();
            if (telegram.available()) labels.put("telegram", "Telegram");
            if (email.available()) labels.put("email", "Email");
            return Collections.unmodifiableMap(labels);
        }

        public List<String> warnings() {
            var warnings = new ArrayList<String>();
            if (telegram.enabled() && !telegram.available()) warnings.add(warning("telegram", telegram.invalidField()));
            if (email.enabled() && !email.available()) warnings.add(warning("email", email.invalidField()));
            return List.copyOf(warnings);
        }

        private static String warning(String channel, String field) {
            return "Канал " + channel + " недоступен: проверьте notifications.delivery." + channel + "." + field;
        }
    }

    public record TelegramSettings(boolean enabled, String botToken, List<String> chatIds, String apiBase,
                                   int timeoutSeconds) {
        private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_:-]+");

        public TelegramSettings {
            chatIds = chatIds == null || chatIds.stream().anyMatch(Objects::isNull) ? List.of()
                    : chatIds.stream().map(String::strip).filter(id -> !id.isEmpty()).toList();
        }

        public static TelegramSettings defaults() {
            return new TelegramSettings(false, "", List.of(), "https://api.telegram.org", 15);
        }

        public boolean available() { return enabled && invalidField() == null; }

        private String invalidField() {
            if (botToken == null || !TOKEN.matcher(botToken).matches()) return "botToken";
            if (chatIds.isEmpty() || chatIds.stream().anyMatch(id -> !requiredText(id))) return "chatIds";
            if (!requiredText(apiBase)) return "apiBase";
            try {
                URI uri = URI.create(apiBase);
                if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) return "apiBase";
            } catch (IllegalArgumentException ex) {
                return "apiBase";
            }
            return validDeliveryTimeout(timeoutSeconds) ? null : "timeoutSeconds";
        }

        @Override
        public String toString() { return "TelegramSettings[enabled=" + enabled + "]"; }
    }

    public record EmailSettings(boolean enabled, String smtpHost, int smtpPort, String security, String username,
                                String password, String from, List<String> to, String subjectPrefix, int timeoutSeconds,
                                boolean providerValid) {
        private static final Set<String> SECURITY_MODES = Set.of("STARTTLS", "SSL", "NONE");
        private static final Pattern ADDRESS = Pattern.compile("[^\\s@,;<>]+@[^\\s@,;<>]+");

        public EmailSettings {
            if (security != null) security = security.strip().toUpperCase(Locale.ROOT);
            to = immutableList(to);
        }

        public EmailSettings(boolean enabled, String smtpHost, int smtpPort, String security, String username,
                             String password, String from, List<String> to, String subjectPrefix, int timeoutSeconds) {
            this(enabled, smtpHost, smtpPort, security, username, password, from, to, subjectPrefix, timeoutSeconds, true);
        }

        public static EmailSettings defaults() {
            return new EmailSettings(false, "", 465, "SSL", "", "", "", List.of(), "JobWatcher", 20);
        }

        public boolean available() { return enabled && invalidField() == null; }

        private String invalidField() {
            if (!providerValid) return "provider";
            if (!requiredText(smtpHost) || !validSmtpHost(smtpHost)) return "smtpHost";
            if (smtpPort < 1 || smtpPort > 65535) return "smtpPort";
            if (security == null || !SECURITY_MODES.contains(security)) return "security";
            if (!requiredText(username)) return "username";
            if (!requiredText(password)) return "password";
            if (!validAddress(from)) return "from";
            if (to.isEmpty() || to.stream().anyMatch(address -> !validAddress(address))) return "to";
            if (!safeText(subjectPrefix)) return "subjectPrefix";
            return validDeliveryTimeout(timeoutSeconds) ? null : "timeoutSeconds";
        }

        private static boolean validSmtpHost(String host) {
            try {
                return host.equalsIgnoreCase(URI.create("smtp://" + host).getHost());
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }

        private static boolean validAddress(String address) {
            return requiredText(address) && ADDRESS.matcher(address).matches();
        }

        @Override
        public String toString() { return "EmailSettings[enabled=" + enabled + "]"; }
    }

    private static boolean validDeliveryTimeout(int seconds) { return seconds >= 1 && seconds <= 300; }

    private static boolean safeText(String value) {
        return value != null && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean requiredText(String value) { return safeText(value) && !value.isBlank(); }

    private static List<String> immutableList(List<String> value) {
        // null в массиве — ошибка только канала, не всего конфига.
        return value == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(value));
    }

    public record Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                       String region, String city, String location, Integer timeoutSeconds, Path templatesDir,
                       boolean maxPagesConfigured, Integer maxParallel, Path companiesFile) {
        static final String DEFAULT_COMPANIES_FILE = "companies.yaml";

        public Site {
            if (maxParallel != null && (maxParallel < 1 || maxParallel > 16)) {
                throw new IllegalArgumentException("sites[].maxParallel: ожидается 1..16");
            }
            if (companiesFile == null && "companies".equals(type)) companiesFile = Path.of(DEFAULT_COMPANIES_FILE);
        }

        public Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                    String region, String city, String location, Integer timeoutSeconds, Path templatesDir,
                    boolean maxPagesConfigured, Integer maxParallel) {
            this(type, enabled, url, area, areaId, maxPages, region, city, location, timeoutSeconds, templatesDir,
                    maxPagesConfigured, maxParallel, null);
        }

        public Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                    String region, String city, String location, Integer timeoutSeconds, Path templatesDir,
                    boolean maxPagesConfigured) {
            this(type, enabled, url, area, areaId, maxPages, region, city, location, timeoutSeconds, templatesDir,
                    maxPagesConfigured, null);
        }

        public Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                    String region, String city, Integer timeoutSeconds, Path templatesDir, boolean maxPagesConfigured) {
            this(type, enabled, url, area, areaId, maxPages, region, city, null, timeoutSeconds, templatesDir,
                    maxPagesConfigured);
        }
        public Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                    String region, String city, Integer timeoutSeconds, Path templatesDir) {
            this(type, enabled, url, area, areaId, maxPages, region, city, timeoutSeconds, templatesDir, maxPages > 0);
        }
        public Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                    String region, String city, Integer timeoutSeconds) {
            this(type, enabled, url, area, areaId, maxPages, region, city, timeoutSeconds, null);
        }
        public Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages) {
            this(type, enabled, url, area, areaId, maxPages, null, null, null);
        }
    }

    public record Filters(List<String> includeKeywords, List<String> excludeKeywords, List<String> excludeCompanies) {
        public Filters {
            includeKeywords = List.copyOf(includeKeywords);
            excludeKeywords = List.copyOf(excludeKeywords);
            excludeCompanies = List.copyOf(excludeCompanies);
        }
    }
}
