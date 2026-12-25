package com.jobwatcher.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.io.IOContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactoryBuilder;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ConfigLoader {
    private static final Set<String> SUPPORTED_TYPES = Set.of("hh", "habr", "trudvsem", "zarplata", "superjob",
            "gorodrabot", "hirehi", "dreamjob", "workaem", "vacario", "linkedin", "companies");
    private static final String DEFAULT_YAML = "/default-config.yaml";
    private static final String DEFAULT_JSON = "/default-config.json";
    private static final String DEFAULT_COMPANIES_YAML = "/default-companies.yaml";
    private static final String LOCAL_YAML = "config.local.yaml";
    private static final Pattern INTERVAL_TOKEN = Pattern.compile("\\p{javaWhitespace}*([0-9]+)(mi?|ss?|h|d)");
    private static final Pattern ENV_REFERENCE = Pattern.compile("\\$\\{(?:env:)?([A-Za-z_][A-Za-z0-9_]*)}");
    private static final String USER_AGENT = "JobWatcher/1.0 (job-watcher@users.noreply.github.com)";
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final YAMLFactory YAML = safeYamlFactory();

    private ConfigLoader() { }

    public static ObjectMapper mapper() { return MAPPER.copy(); }

    public static Path resolve(Path explicit) {
        if (explicit != null) return absolute(explicit);
        String property = System.getProperty("jobwatcher.config");
        if (property != null && !property.isBlank()) return absolute(Path.of(property));
        Path local = absolute(Path.of("config.yaml"));
        if (Files.exists(local)) return local;
        Path jarDir = null;
        try {
            Path code = Path.of(ConfigLoader.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(code)) jarDir = code.getParent();
        } catch (Exception ignored) {
            // В режиме IDE конфиг создаётся в рабочей папке.
        }
        if (jarDir != null && Files.exists(jarDir.resolve("config.yaml"))) return jarDir.resolve("config.yaml");
        Path legacy = local.resolveSibling("config.json");
        if (Files.exists(legacy)) return legacy;
        if (jarDir != null && Files.exists(jarDir.resolve("config.json"))) return jarDir.resolve("config.json");
        return local;
    }

    public static AppConfig load(Path path) throws IOException {
        return load(path, System::getenv);
    }

    public static AppConfig load(Path path, Function<String, String> envResolver) throws IOException {
        path = absolute(path);
        boolean yaml = isYaml(path);
        String syntaxError = "Некорректный конфиг: проверьте синтаксис " + (yaml ? "YAML" : "JSON") + " и корневой объект";
        if (Files.notExists(path)) {
            Files.createDirectories(path.getParent());
            try (var stream = resource(yaml ? DEFAULT_YAML : DEFAULT_JSON)) { Files.copy(stream, path); }
            if (yaml) copyDefaultCompanies(path.resolveSibling(AppConfig.Site.DEFAULT_COMPANIES_FILE));
            throw new IOException("Создан пример конфига: " + path + ". Проверьте настройки и повторите запуск или нажмите «Обновить список».");
        }
        ObjectNode tree;
        try (var stream = Files.newInputStream(path)) {
            tree = readTree(stream, yaml, syntaxError, false);
        }
        if (!yaml) return bind(tree, path, envResolver, List.of(), "", true);

        Path local = localConfigPath(path);
        if (path.equals(local)) return bind(tree, path, envResolver, List.of(), "", false);
        ObjectNode overlay;
        try (var stream = Files.newInputStream(local)) {
            overlay = readTree(stream, true, "Некорректный конфиг " + LOCAL_YAML + ": проверьте синтаксис YAML и корневой объект", true);
        } catch (NoSuchFileException ex) {
            return bind(tree, path, envResolver,
                    List.of("Файл " + LOCAL_YAML + " не найден; используются настройки общего конфига"), "", false);
        } catch (IOException ex) {
            // Не передаём сообщение и cause: YAML может содержать секреты.
            throw new IOException("Не удалось загрузить " + LOCAL_YAML + ": проверьте доступ, синтаксис YAML и структуру полей");
        }
        return bind(tree, path, envResolver, List.of(), " (общий конфиг и " + LOCAL_YAML + ")", false, overlay);
    }

    public static AppConfig defaults(Path path) throws IOException {
        try (var stream = resource(DEFAULT_YAML)) {
            var tree = readTree(stream, true, "Некорректный встроенный конфиг YAML", false);
            return bind(tree, absolute(path), System::getenv, List.of(), "", false);
        }
    }

    private static InputStream resource(String name) throws IOException {
        var stream = ConfigLoader.class.getResourceAsStream(name);
        if (stream == null) throw new IOException("Отсутствует встроенный ресурс " + name);
        return stream;
    }

    private static void copyDefaultCompanies(Path path) throws IOException {
        try (var stream = ConfigLoader.class.getResourceAsStream(DEFAULT_COMPANIES_YAML)) {
            if (stream != null) Files.copy(stream, path);
        } catch (FileAlreadyExistsException ignored) {
            // Не заменяем каталог пользователя.
        }
    }

    public static boolean isYaml(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) return false;
        String name = fileName.toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".yaml") || name.endsWith(".yml");
    }

    public static Path localConfigPath(Path path) {
        return absolute(path).resolveSibling(LOCAL_YAML);
    }

    static ObjectNode readYamlObject(InputStream stream, String error) throws IOException {
        return readTree(stream, true, error, false);
    }

    private static ObjectNode readTree(InputStream stream, boolean yaml, String error, boolean allowEmpty) throws IOException {
        try {
            JsonNode node;
            if (yaml) {
                try (var parser = YAML.createParser(new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()))) {
                    if (allowEmpty && parser.nextToken() == null) return MAPPER.createObjectNode();
                    node = MAPPER.readTree(parser);
                }
            } else {
                node = MAPPER.readTree(stream);
            }
            if (node instanceof ObjectNode object) return object;
        } catch (IOException | YAMLException | IllegalArgumentException ex) {
            // Jackson/SnakeYAML могут включать исходный текст в сообщение и cause.
            throw new IOException(error);
        }
        throw new IOException(error);
    }

    private static YAMLFactory safeYamlFactory() {
        var options = new LoaderOptions();
        options.setCodePointLimit(1_048_576);
        options.setAllowDuplicateKeys(false);
        return new SafeYamlFactory(YAMLFactory.builder().loaderOptions(options)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).build()));
    }

    private static final class SafeYamlFactory extends YAMLFactory {
        private SafeYamlFactory(YAMLFactoryBuilder builder) { super(builder); }

        @Override
        protected YAMLParser _createParser(Reader reader, IOContext context) {
            return new YAMLParser(context, _parserFeatures, _yamlParserFeatures, _loaderOptions, _objectCodec, reader) {
                @Override
                protected Event getEvent() {
                    Event event = super.getEvent();
                    // JSON-совместимое подмножество YAML: без тегов, ссылок и якорей.
                    if (event instanceof AliasEvent || event instanceof NodeEvent node && node.getAnchor() != null
                            || event instanceof CollectionStartEvent collection && collection.getTag() != null
                            || event instanceof ScalarEvent scalar && scalar.getTag() != null) {
                        throw new YAMLException("Теги, ссылки и якоря YAML не поддерживаются");
                    }
                    return event;
                }
            };
        }
    }

    private static void merge(ObjectNode base, ObjectNode overlay) {
        overlay.fields().forEachRemaining(field -> {
            if (base.get(field.getKey()) instanceof ObjectNode baseObject && field.getValue() instanceof ObjectNode overlayObject) {
                merge(baseObject, overlayObject);
            } else {
                base.set(field.getKey(), field.getValue());
            }
        });
    }

    private static void mergeYaml(ObjectNode base, ObjectNode overlay, EnvExpansion env) {
        if (base.get("sites") instanceof ArrayNode baseSites && overlay.get("sites") instanceof ArrayNode localSites) {
            var sites = new LinkedHashMap<String, ObjectNode>();
            mergeSites(sites, baseSites, env);
            mergeSites(sites, localSites, env);
            overlay.set("sites", MAPPER.createArrayNode().addAll(sites.values()));
        }
        merge(base, overlay);
    }

    private static void mergeSites(Map<String, ObjectNode> sites, ArrayNode entries, EnvExpansion env) {
        for (JsonNode entry : entries) {
            if (!(entry instanceof ObjectNode site)) throw new IllegalArgumentException("sites[]: ожидается объект");
            String type = normalizeSiteType(env.expand(site.path("type")).textValue());
            var previous = sites.putIfAbsent(type, site);
            if (previous != null) merge(previous, site);
        }
    }

    private static String normalizeSiteType(String type) {
        if (type == null || type.isBlank()) throw new IllegalArgumentException("sites[].type пуст");
        return type.strip().toLowerCase(Locale.ROOT);
    }

    private static AppConfig bind(ObjectNode tree, Path path, Function<String, String> envResolver,
                                  List<String> warnings, String context, boolean legacyJson) throws IOException {
        return bind(tree, path, envResolver, warnings, context, legacyJson, null);
    }

    private static AppConfig bind(ObjectNode tree, Path path, Function<String, String> envResolver,
                                  List<String> warnings, String context, boolean legacyJson, ObjectNode overlay) throws IOException {
        var env = new EnvExpansion(Objects.requireNonNull(envResolver));
        try {
            if (overlay != null) mergeYaml(tree, overlay, env);
            if (tree.get("ui") instanceof ObjectNode ui && ui.hasNonNull("intervalPresets")) {
                ui.remove("intervalOptionsMinutes");
            }
            env.expand(tree, tree.get("ui"));
            JsonNode themeValue = tree.path("ui").path("theme");
            String theme = themeValue.isMissingNode() ? AppConfig.UiSettings.DEFAULT_THEME : themeValue.textValue();
            try {
                AppConfig.UiSettings.validateTheme(theme);
            } catch (IllegalArgumentException ex) {
                throw new IOException("Некорректный конфиг: " + ex.getMessage() + context);
            }
            return convert(MAPPER.treeToValue(tree, RawConfig.class), path, warnings, legacyJson);
        } catch (JsonProcessingException ex) {
            throw new IOException("Некорректный конфиг: проверьте типы значений" + context);
        } catch (EnvResolutionException ex) {
            throw new IOException("Некорректный конфиг: не удалось прочитать переменные окружения" + context);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректный конфиг: проверьте значения полей и переменных окружения" + context);
        }
    }

    private static final class EnvExpansion {
        private final Function<String, String> resolver;

        private EnvExpansion(Function<String, String> resolver) { this.resolver = resolver; }

        private JsonNode expand(JsonNode value) {
            return expand(value, null);
        }

        private JsonNode expand(JsonNode value, JsonNode ui) {
            if (value instanceof ObjectNode object) {
                object.fields().forEachRemaining(field -> {
                    // Сохранённые названия компаний — литералы, даже если содержат ${...}.
                    if (object != ui || !"companyFilter".equals(field.getKey())) {
                        field.setValue(expand(field.getValue(), ui));
                    }
                });
            } else if (value instanceof ArrayNode array) {
                for (int i = 0; i < array.size(); i++) array.set(i, expand(array.get(i), ui));
            } else if (value != null && value.isTextual()) {
                String text = value.textValue();
                if (text.contains("${")) return TextNode.valueOf(expand(text));
            }
            return value;
        }

        private String expand(String text) {
            Matcher matcher = ENV_REFERENCE.matcher(text);
            return matcher.replaceAll(match -> {
                String value;
                try {
                    value = resolver.apply(match.group(1));
                } catch (RuntimeException ex) {
                    throw new EnvResolutionException();
                }
                return Matcher.quoteReplacement(value == null ? "" : value);
            });
        }
    }

    private static final class EnvResolutionException extends RuntimeException { }

    public static Duration parseInterval(String interval, Long minutes) {
        try {
            if (interval == null) {
                if (minutes == null) return Duration.ofHours(12);
                if (minutes <= 0) throw new IllegalArgumentException("intervalMinutes должен быть больше нуля");
                return bounded(Duration.ofMinutes(minutes));
            }
            String text = interval.strip().toLowerCase(Locale.ROOT);
            var matcher = INTERVAL_TOKEN.matcher(text);
            Duration result = Duration.ZERO;
            int position = 0;
            while (position < text.length()) {
                matcher.region(position, text.length());
                if (!matcher.lookingAt()) {
                    throw new IllegalArgumentException("interval: ожидаются числа с суффиксами d, h, m/mi, s/ss, например 1h30m");
                }
                long value = Long.parseLong(matcher.group(1));
                result = result.plus(switch (matcher.group(2)) {
                    case "s", "ss" -> Duration.ofSeconds(value);
                    case "m", "mi" -> Duration.ofMinutes(value);
                    case "h" -> Duration.ofHours(value);
                    default -> Duration.ofDays(value);
                });
                position = matcher.end();
            }
            if (result.isZero()) throw new IllegalArgumentException("interval должен быть больше нуля");
            return bounded(result);
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new IllegalArgumentException("Слишком большой interval", ex);
        }
    }

    private static Duration bounded(Duration duration) {
        duration.toMillis();
        return duration;
    }

    private static AppConfig convert(RawConfig raw, Path path, List<String> warnings, boolean legacyJson) {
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
        List<AppConfig.Query> queries = legacyJson && categories.isEmpty() ? validatedQueries(raw.queries()) : List.of();
        List<AppConfig.Site> sites = list(raw.sites()).stream().map(site -> {
            String type = normalizeSiteType(site.type());
            String url = site.url();
            boolean companies = "companies".equals(type);
            if (on(site.enabled()) && SUPPORTED_TYPES.contains(type)
                    && !(companies && (url == null || url.isBlank())) && !isHttpUrl(url)) {
                throw new IllegalArgumentException("sites[].url: ожидается HTTP(S) URL для " + type);
            }
            String companiesFile = site.companiesFile();
            if (companies) companiesFile = blankDefault(companiesFile, AppConfig.Site.DEFAULT_COMPANIES_FILE);
            Path companiesPath = companiesFile == null || companiesFile.isBlank() ? null
                    : path.getParent().resolve(companiesFile.strip()).normalize();
            Integer timeout = site.timeoutSeconds();
            if (timeout != null && (timeout < 5 || timeout > 300)) {
                throw new IllegalArgumentException("sites[].timeoutSeconds должен быть в диапазоне 5–300");
            }
            int pages = site.maxPages() == null ? 2 : site.maxPages();
            if (pages < 1 || pages > 50) throw new IllegalArgumentException("sites[].maxPages должен быть в диапазоне 1–50");
            if (site.areaId() != null && site.areaId() <= 0) throw new IllegalArgumentException("sites[].areaId должен быть больше нуля");
            return new AppConfig.Site(type, on(site.enabled()), url, site.area(), site.areaId(), pages,
                    site.region() == null ? null : site.region().strip(), site.city() == null ? null : site.city().strip(),
                    site.location() == null ? null : site.location().strip(), timeout,
                    path.getParent().resolve("sources"), site.maxPages() != null, site.maxParallel(), companiesPath);
        }).toList();
        RawFilters rawFilters = raw.filters();
        var filters = rawFilters == null ? new AppConfig.Filters(List.of(), List.of(), List.of()) : new AppConfig.Filters(
                list(rawFilters.includeKeywords()), list(rawFilters.excludeKeywords()), list(rawFilters.excludeCompanies()));
        if (categories.isEmpty()) {
            if (legacyJson) {
                categories = List.of(AppConfig.legacyCategory(queries, filters));
            } else {
                warnings = new ArrayList<>(warnings);
                warnings.add("Не настроены категории (categories); задайте их в config.local.yaml. Поиск вакансий не выполняется");
            }
        }
        String dir = raw.storage() == null ? null : raw.storage().dataDir();
        Path dataDir = path.getParent().resolve(blankDefault(dir, "data")).normalize();
        var notices = notificationSettings(raw.notifications(), raw.emailProviders());
        return new AppConfig(parseInterval(raw.interval(), raw.intervalMinutes()), on(raw.runOnStart()), queries,
                legacyJson && raw.levelWords() == null ? LegacyLevelWords.VALUE : list(raw.levelWords()), sites, filters,
                notices.windowsToast(), blankDefault(raw.userAgent(), USER_AGENT), dataDir, categories,
                 httpSettings(raw.http()), pollingSettings(raw.polling()), uiSettings(raw.ui()), notices, warnings);
    }

    private static final class LegacyLevelWords {
        private static final List<String> VALUE = load();
        private static List<String> load() {
            try (var stream = resource(DEFAULT_JSON)) {
                var tree = readTree(stream, false, "Некорректный встроенный конфиг JSON", false);
                return List.copyOf(list(MAPPER.treeToValue(tree, RawConfig.class).levelWords()));
            } catch (IOException ex) {
                throw new IllegalStateException("Не удалось прочитать встроенный конфиг", ex);
            }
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

    private static AppConfig.PollingSettings pollingSettings(RawPolling raw) {
        var defaults = AppConfig.PollingSettings.defaults();
        if (raw == null) return defaults;
        return new AppConfig.PollingSettings(raw.concurrency() == null ? defaults.concurrency() : raw.concurrency(),
                raw.maxPerHost() == null ? defaults.maxPerHost() : raw.maxPerHost());
    }

    private static AppConfig.UiSettings uiSettings(RawUi raw) {
        var defaults = AppConfig.UiSettings.defaults();
        if (raw == null) return defaults;
        int logMaxLines = bounded("ui.logMaxLines", raw.logMaxLines(), defaults.logMaxLines(), 1, 10_000);
        int windowWidth = bounded("ui.windowWidth", raw.windowWidth(), defaults.windowWidth(), 400, 4000);
        int windowHeight = bounded("ui.windowHeight", raw.windowHeight(), defaults.windowHeight(), 400, 4000);
        String theme = raw.theme() == null ? defaults.theme() : raw.theme();
        List<Integer> intervals;
        List<String> presets;
        if (raw.intervalPresets() != null) {
            presets = list(raw.intervalPresets()).stream().map(String::strip).distinct().toList();
            intervals = presets.stream().map(preset -> parseInterval(preset, null))
                    .filter(duration -> duration.toSeconds() % 60 == 0 && duration.toMinutes() <= Integer.MAX_VALUE)
                    .map(duration -> (int) duration.toMinutes()).distinct().toList();
        } else if (raw.intervalOptionsMinutes() == null) {
            intervals = defaults.intervalOptionsMinutes();
            presets = defaults.intervalPresets();
        } else {
            intervals = list(raw.intervalOptionsMinutes()).stream().distinct().toList();
            if (intervals.stream().anyMatch(minutes -> minutes <= 0)) {
                throw new IllegalArgumentException("ui.intervalOptionsMinutes: минуты должны быть положительными");
            }
            presets = intervals.stream().map(minutes -> minutes + "m").toList();
        }
        return new AppConfig.UiSettings(intervals, logMaxLines, windowWidth, windowHeight, presets, theme,
                 raw.hiddenColumns(), raw.levelFilter(), raw.companyFilter());
    }

    private static AppConfig.NotificationSettings notificationSettings(RawNotifications raw, Map<String, JsonNode> providers) {
        if (raw == null) return new AppConfig.NotificationSettings(true, 8, 3, 200);
        return new AppConfig.NotificationSettings(on(raw.windowsToast()),
                bounded("notifications.toastTimeoutSeconds", raw.toastTimeoutSeconds(), 8, 1, 300),
                bounded("notifications.maxToastTitles", raw.maxToastTitles(), 3, 1, 50),
                bounded("notifications.toastMaxLength", raw.toastMaxLength(), 200, 1, 4000), deliverySettings(raw.delivery(), providers));
    }

    private static AppConfig.DeliverySettings deliverySettings(RawDelivery raw, Map<String, JsonNode> providers) {
        var defaults = AppConfig.DeliverySettings.defaults();
        if (raw == null) return defaults;
        return new AppConfig.DeliverySettings(
                bounded("notifications.delivery.batchSize", raw.batchSize(), defaults.batchSize(), 1, Integer.MAX_VALUE),
                telegramSettings(raw.telegram()), emailSettings(raw.email(), providers));
    }

    private static AppConfig.TelegramSettings telegramSettings(JsonNode raw) {
        var defaults = AppConfig.TelegramSettings.defaults();
        if (!channelEnabled(raw)) return defaults;
        JsonNode ids = raw.path("chatIds");
        List<String> chatIds = ids.isTextual() ? List.of(ids.textValue().split(",", -1)) : strings(raw, "chatIds");
        return new AppConfig.TelegramSettings(true, text(raw, "botToken", defaults.botToken()), chatIds,
                text(raw, "apiBase", defaults.apiBase()), integer(raw, "timeoutSeconds", defaults.timeoutSeconds()));
    }

    private static AppConfig.EmailSettings emailSettings(JsonNode raw, Map<String, JsonNode> providers) {
        var defaults = AppConfig.EmailSettings.defaults();
        if (!channelEnabled(raw)) return defaults;
        JsonNode profile = null;
        boolean providerValid = true;
        JsonNode provider = raw.get("provider");
        boolean custom = false;
        if (provider != null && !provider.isNull()) {
            String name = provider.isTextual() ? provider.textValue().strip() : "";
            custom = "custom".equalsIgnoreCase(name);
            if (!custom) {
                profile = providers == null || name.isEmpty() ? null : providers.get(name);
                providerValid = profile != null && profile.isObject();
            }
        }
        String smtpHost = profile == null ? defaults.smtpHost() : text(profile, "smtpHost", defaults.smtpHost());
        int smtpPort = profile == null ? (custom ? 0 : defaults.smtpPort()) : integer(profile, "smtpPort", defaults.smtpPort());
        String security = profile == null ? defaults.security() : text(profile, "security", defaults.security());
        return new AppConfig.EmailSettings(true,
                text(raw, "smtpHost", smtpHost), integer(raw, "smtpPort", smtpPort), text(raw, "security", security),
                text(raw, "username", defaults.username()), text(raw, "password", defaults.password()),
                text(raw, "from", defaults.from()), strings(raw, "to"), text(raw, "subjectPrefix", defaults.subjectPrefix()),
                integer(raw, "timeoutSeconds", defaults.timeoutSeconds()), providerValid);
    }

    private static boolean channelEnabled(JsonNode value) {
        if (value == null || value.isNull()) return false;
        if (!value.isObject()) throw new IllegalArgumentException("notifications.delivery: ожидается объект настроек канала");
        JsonNode enabled = value.path("enabled");
        if (enabled.isMissingNode() || enabled.isNull()) return false;
        if (enabled.isBoolean()) return enabled.booleanValue();
        if (enabled.isTextual()) {
            String text = enabled.textValue().strip();
            if ("true".equalsIgnoreCase(text)) return true;
            if ("false".equalsIgnoreCase(text)) return false;
        }
        throw new IllegalArgumentException("notifications.delivery: enabled должен быть true или false");
    }

    private static String text(JsonNode raw, String field, String fallback) {
        JsonNode value = raw.path(field);
        if (value.isMissingNode() || value.isNull()) return fallback;
        return value.textValue();
    }

    private static int integer(JsonNode raw, String field, int fallback) {
        JsonNode value = raw.path(field);
        if (value.isMissingNode() || value.isNull()) return fallback;
        if (value.isIntegralNumber() && value.canConvertToInt()) return value.intValue();
        if (value.isTextual()) {
            try {
                return Integer.parseInt(value.textValue().strip());
            } catch (NumberFormatException ignored) {
                // Неверный тип или диапазон делает канал недоступным.
            }
        }
        return 0;
    }

    private static List<String> strings(JsonNode raw, String field) {
        JsonNode value = raw.path(field);
        if (!value.isArray()) return List.of();
        var values = new ArrayList<String>();
        value.forEach(item -> values.add(item.textValue()));
        return values;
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
    static boolean isHttpUrl(String value) {
        if (value == null) return false;
        try {
            URI uri = URI.create(value);
            return uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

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
                               List<RawCategory> categories, RawHttp http, RawPolling polling, RawUi ui,
                               Map<String, JsonNode> emailProviders) { }
    private record RawCategory(String id, String label, List<AppConfig.Query> queries,
                               List<String> includeKeywords, List<String> excludeKeywords) { }
    private record RawSite(String type, Boolean enabled, String url, String area, Integer areaId, Integer maxPages,
                           String region, String city, String location, Integer timeoutSeconds, Integer maxParallel,
                           String companiesFile) { }
    private record RawFilters(List<String> includeKeywords, List<String> excludeKeywords, List<String> excludeCompanies) { }
    private record RawHttp(Integer defaultTimeoutSeconds, String browserUserAgent, Integer retries, Integer retryDelayMs,
                           Integer maxResponseBytes, Integer hhApiPauseSeconds) { }
    private record RawPolling(Integer concurrency, Integer maxPerHost) { }
    private record RawUi(List<Integer> intervalOptionsMinutes, List<String> intervalPresets, Integer logMaxLines,
                            Integer windowWidth, Integer windowHeight, String theme, List<String> hiddenColumns,
                            List<String> levelFilter, List<String> companyFilter) { }
    private record RawNotifications(Boolean windowsToast, Integer toastTimeoutSeconds, Integer maxToastTitles,
                                    Integer toastMaxLength, RawDelivery delivery) { }
    private record RawDelivery(Integer batchSize, JsonNode telegram, JsonNode email) { }
    private record RawStorage(String dataDir) { }
}
