package com.jobwatcher.source;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobwatcher.config.AppConfig.Site;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.jsoup.select.QueryParser;
import org.jsoup.select.Selector.SelectorParseException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static com.jobwatcher.source.SourceSupport.normalize;
import static com.jobwatcher.source.SourceSupport.text;

public final class SourceTemplate {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern TYPE = Pattern.compile("[a-z0-9][a-z0-9_-]*");
    private static final Pattern HOST = Pattern.compile("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?");
    private static final Map<String, SourceTemplate> BUILTINS = new ConcurrentHashMap<>();

    private final ObjectNode data;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    private SourceTemplate(ObjectNode data) {
        this.data = data;
        validateSelector(value("cardSelector"));
        validateSelector(value("anchorSelector"));
        if (find("selectors").isObject()) {
            find("selectors").elements().forEachRemaining(selector -> validateSelector(selector.asText("")));
        }
        if (find("fields").isObject()) {
            find("fields").elements().forEachRemaining(SourceTemplate::validateField);
        }
        Pattern path = pattern("vacancyPathRegex");
        if (path != null && path.matcher("").groupCount() == 0) {
            throw new IllegalArgumentException("vacancyPathRegex должен содержать группу для ID");
        }
        if (data.has("allowedHosts")) validateHosts(find("allowedHosts"));
        if (data.has("vacancyPathRegex") && path == null) {
            throw new IllegalArgumentException("vacancyPathRegex не может быть пустым");
        }
        if (find("regex").isObject()) {
            find("regex").fieldNames().forEachRemaining(name -> pattern("regex." + name));
        }
    }

    public static SourceTemplate load(String type, Path overridesDir) throws IOException {
        String name = checkedType(type);
        SourceTemplate base;
        try {
            base = builtin(name);
        } catch (UncheckedIOException ex) {
            throw ex.getCause();
        }
        if (overridesDir == null) return base;

        Path file = overridesDir.resolve(name + ".json");
        try (InputStream input = Files.newInputStream(file)) {
            SourceTemplate template = new SourceTemplate(merge(base.data.deepCopy(), readObject(input)));
            for (String key : List.of("cardSelector", "anchorSelector")) {
                if (!base.value(key).isBlank() && template.value(key).isBlank()) {
                    throw new IllegalArgumentException(key + " не может быть пустым");
                }
            }
            return template;
        } catch (NoSuchFileException ex) {
            return base;
        } catch (IOException | IllegalArgumentException ex) {
            throw new IOException("Некорректный шаблон источника: " + file + ": " + ex.getMessage(), ex);
        }
    }

    public static SourceTemplate builtin(String type) {
        try {
            return BUILTINS.computeIfAbsent(checkedType(type), SourceTemplate::readBuiltin);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static SourceTemplate readBuiltin(String type) {
        String resource = "/sources/" + type + ".json";
        try (InputStream input = SourceTemplate.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Встроенный шаблон источника не найден: " + resource);
            return new SourceTemplate(readObject(input));
        } catch (IOException | IllegalArgumentException ex) {
            throw new UncheckedIOException(new IOException("Не удалось загрузить шаблон " + resource, ex));
        }
    }

    private static String checkedType(String type) throws IOException {
        String normalized = type == null ? "" : type.strip().toLowerCase(Locale.ROOT);
        if (!TYPE.matcher(normalized).matches()) throw new IOException("Некорректный тип источника: " + type);
        return normalized;
    }

    private static ObjectNode readObject(InputStream input) throws IOException {
        JsonNode node = MAPPER.readTree(input);
        if (node instanceof ObjectNode object) return object;
        throw new IOException("Ожидается JSON-объект");
    }

    private static ObjectNode merge(ObjectNode base, ObjectNode override) {
        override.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (value instanceof ObjectNode child && base.get(key) instanceof ObjectNode parent) {
                merge(parent, child);
            } else {
                base.set(key, value);
            }
        });
        return base;
    }

    private JsonNode find(String key) {
        JsonNode current = data;
        String remaining = key;
        while (!current.has(remaining)) {
            int dot = remaining.indexOf('.');
            if (dot < 0) break;
            current = current.path(remaining.substring(0, dot));
            remaining = remaining.substring(dot + 1);
        }
        return current.path(remaining);
    }

    public String value(String key) {
        return value(key, "");
    }

    public String value(String key, String fallback) {
        JsonNode node = find(key);
        return node.isValueNode() && !node.isNull() ? node.asText() : fallback;
    }

    public int number(String key, int fallback) {
        try {
            return Integer.parseInt(value(key).strip());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public int maxPages(Site site) {
        return site.maxPagesConfigured() && site.maxPages() > 0
                ? site.maxPages() : Math.clamp(number("search.maxPagesDefault", 2), 1, 50);
    }

    public List<String> values(String key) {
        JsonNode node = find(key);
        if (!node.isArray()) return node.isValueNode() && !node.isNull() ? List.of(node.asText()) : List.of();
        List<String> values = new ArrayList<>();
        node.forEach(value -> {
            if (value.isValueNode() && !value.isNull()) values.add(value.asText());
        });
        return List.copyOf(values);
    }

    Map<String, String> parameters(String key) {
        var result = new LinkedHashMap<String, String>();
        find(key).fields().forEachRemaining(entry -> {
            if (entry.getValue().isValueNode() && !entry.getValue().isNull()) {
                result.put(entry.getKey(), entry.getValue().asText());
            }
        });
        return result;
    }

    public Pattern pattern(String key) {
        String expression = value(key);
        return expression.isBlank() ? null : patterns.computeIfAbsent(key, ignored -> Pattern.compile(expression));
    }

    public Element element(Element context, String selectorKey) {
        String selector = value(selectorKey);
        return context == null || selector.isBlank() ? null : context.selectFirst(selector);
    }

    public Elements elements(Element context, String selectorKey) {
        String selector = value(selectorKey);
        return context == null || selector.isBlank() ? new Elements() : context.select(selector);
    }

    public String field(Element card, String name) {
        JsonNode rules = find("fields." + name);
        if (!rules.isArray()) return extract(card, rules);
        for (JsonNode rule : rules) {
            String value = extract(card, rule);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String extract(Element card, JsonNode rule) {
        if (card == null || (!rule.isObject() && !rule.isTextual())) return "";
        String selector = selector(rule);
        Element element = selector.isBlank() ? card : card.selectFirst(selector);
        String attribute = rule.path("attribute").asText("");
        return attribute.isBlank() ? text(element) : element == null ? "" : normalize(element.attr(attribute));
    }

    private static String selector(JsonNode rule) {
        return rule.isTextual() ? rule.asText() : rule.path("selector").asText("");
    }

    private static void validateField(JsonNode rule) {
        if (rule.isArray()) rule.forEach(SourceTemplate::validateField);
        else validateSelector(selector(rule));
    }

    private static void validateSelector(String selector) {
        if (selector.isBlank()) return;
        try {
            QueryParser.parse(selector);
        } catch (SelectorParseException ex) {
            throw new IllegalArgumentException("Некорректный CSS-селектор: " + selector, ex);
        }
    }

    private static void validateHosts(JsonNode hosts) {
        if (!hosts.isArray() || hosts.isEmpty()) {
            throw new IllegalArgumentException("allowedHosts должен быть непустым массивом доменов");
        }
        for (JsonNode host : hosts) {
            String value = host.asText("").strip().toLowerCase(Locale.ROOT);
            String domain = value.startsWith("*.") ? value.substring(2) : value;
            if (!host.isTextual() || !HOST.matcher(domain).matches() || domain.contains("..")) {
                throw new IllegalArgumentException("Некорректный домен в allowedHosts: " + host);
            }
        }
    }

    // Домен без маски включает сам домен и его поддомены; *.domain — только поддомены.
    SourceSupport.Link vacancyLink(String baseUrl, String href) {
        Pattern path = pattern("vacancyPathRegex");
        if (path == null) return null;
        for (String entry : values("allowedHosts")) {
            String host = entry.strip().toLowerCase(Locale.ROOT);
            boolean subdomainsOnly = host.startsWith("*.");
            if (subdomainsOnly) host = host.substring(2);
            var link = SourceSupport.vacancyLink(baseUrl, href, host, path);
            if (link != null && link.id() != null && !link.id().isBlank()
                    && (!subdomainsOnly || !host.equalsIgnoreCase(URI.create(link.url()).getHost()))) {
                return link;
            }
        }
        return null;
    }
}
