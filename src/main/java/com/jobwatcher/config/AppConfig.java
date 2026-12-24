package com.jobwatcher.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;

public record AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                        List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir,
                        List<Category> categories, HttpSettings http, PollingSettings polling, UiSettings ui,
                        NotificationSettings notifications) {
    public AppConfig {
        queries = List.copyOf(queries);
        levelWords = List.copyOf(levelWords);
        sites = List.copyOf(sites);
        categories = categories.isEmpty() ? List.of(new Category("java", "Java", queries,
                filters.includeKeywords(), filters.excludeKeywords())) : List.copyOf(categories);
    }

    public AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                     List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir,
                     List<Category> categories) {
        this(interval, runOnStart, queries, levelWords, sites, filters, windowsToast, userAgent, dataDir,
                categories, HttpSettings.defaults(), new PollingSettings(4), UiSettings.defaults(),
                new NotificationSettings(windowsToast, 8, 3, 200));
    }

    public AppConfig(Duration interval, boolean runOnStart, List<Query> queries, List<String> levelWords,
                     List<Site> sites, Filters filters, boolean windowsToast, String userAgent, Path dataDir) {
        this(interval, runOnStart, queries, levelWords, sites, filters, windowsToast, userAgent, dataDir, List.of());
    }

    public Map<String, String> categoryLabels() {
        var result = new LinkedHashMap<String, String>();
        categories.forEach(category -> result.put(category.id(), category.label()));
        return Collections.unmodifiableMap(result);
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

    public record PollingSettings(int concurrency) { }

    public record UiSettings(List<Integer> intervalOptionsMinutes, int logMaxLines, int windowWidth, int windowHeight) {
        public UiSettings { intervalOptionsMinutes = List.copyOf(intervalOptionsMinutes); }

        public static UiSettings defaults() {
            return new UiSettings(List.of(15, 30, 60, 120, 180, 360, 720, 1440), 200, 1200, 750);
        }
    }

    public record NotificationSettings(boolean windowsToast, int toastTimeoutSeconds, int maxToastTitles, int toastMaxLength) { }

    public record Site(String type, boolean enabled, String url, String area, Integer areaId, int maxPages,
                       String region, String city, Integer timeoutSeconds, Path templatesDir, boolean maxPagesConfigured) {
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
