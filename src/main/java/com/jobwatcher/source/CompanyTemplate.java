package com.jobwatcher.source;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.nodes.Element;
import org.jsoup.select.QueryParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static com.jobwatcher.source.SourceSupport.*;

final class CompanyTemplate {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]*");
    private static final Locale RUSSIAN = Locale.forLanguageTag("ru");

    private final ObjectNode data;
    private final Pattern vacancyPath;
    private final List<DateTimeFormatter> dateFormats;

    private CompanyTemplate(ObjectNode data) {
        this.data = data;
        String path = value("listingPath");
        if (!path.isBlank() && (!path.startsWith("/") || path.startsWith("//")
                || !path.equals(URI.create(path).getRawPath()))) {
            throw new IllegalArgumentException("listingPath: ожидается абсолютный путь без параметров");
        }
        if (value("cardSelector").isBlank()) throw new IllegalArgumentException("Не задан cardSelector");
        for (String key : List.of("cardSelector", "anchorSelector", "emptySelector", "nextSelector")) {
            validateSelector(value(key));
        }
        var fields = data.path("fields");
        if (!fields.isObject() || !fields.has("title")) throw new IllegalArgumentException("Не задан fields.title");
        fields.elements().forEachRemaining(rule -> {
            if (!rule.isObject() && !rule.isTextual()) throw new IllegalArgumentException("Некорректное поле карточки");
            validateSelector(selector(rule));
        });
        vacancyPath = Pattern.compile(value("vacancyPathRegex"));
        if (value("idQueryParameter").isBlank() && vacancyPath.matcher("").groupCount() == 0) {
            throw new IllegalArgumentException("Укажите группу ID в vacancyPathRegex или idQueryParameter");
        }
        if (value("vacancyPathRegex").isBlank()) throw new IllegalArgumentException("Не задан vacancyPathRegex");
        if (data.has("allowedHosts")) {
            var hosts = data.path("allowedHosts");
            if (!hosts.isArray() || hosts.isEmpty()) throw new IllegalArgumentException("allowedHosts должен быть непустым массивом");
            for (var host : hosts) {
                String domain = host.asText("");
                if (!host.isTextual() || !domain.equalsIgnoreCase(URI.create("https://" + domain).getHost())) {
                    throw new IllegalArgumentException("Некорректный allowedHosts");
                }
            }
        }
        var formats = new ArrayList<DateTimeFormatter>();
        for (var format : data.path("dateFormats")) {
            formats.add(DateTimeFormatter.ofPattern(format.asText(), RUSSIAN).withResolverStyle(ResolverStyle.STRICT));
        }
        dateFormats = List.copyOf(formats);
    }

    static CompanyTemplate load(String name, Path overrides) throws IOException {
        String id = name.toLowerCase(Locale.ROOT);
        if (!NAME.matcher(id).matches()) throw new IOException("Некорректное имя шаблона «" + name + "»");
        String relative = "companies/" + id + ".json";
        try {
            ObjectNode data;
            try (var stream = CompanyTemplate.class.getResourceAsStream("/sources/" + relative)) {
                data = stream == null ? null : read(stream);
            }
            if (overrides != null) {
                try (var stream = Files.newInputStream(overrides.resolve(relative))) {
                    var custom = read(stream);
                    data = data == null ? custom : merge(data, custom);
                } catch (NoSuchFileException ignored) {
                    // При отсутствии файла используется встроенный шаблон.
                }
            }
            if (data == null) throw new IOException("Неизвестный шаблон «" + name + "»");
            return new CompanyTemplate(data);
        } catch (RuntimeException ex) {
            throw new IOException("Некорректный шаблон «" + name + "»: " + ex.getMessage(), ex);
        }
    }

    private static ObjectNode read(InputStream input) throws IOException {
        if (MAPPER.readTree(input) instanceof ObjectNode object) return object;
        throw new IOException("Шаблон компании должен быть JSON-объектом");
    }

    private static ObjectNode merge(ObjectNode base, ObjectNode custom) {
        custom.fields().forEachRemaining(entry -> {
            if (entry.getValue() instanceof ObjectNode child && base.get(entry.getKey()) instanceof ObjectNode parent) {
                merge(parent, child);
            } else {
                base.set(entry.getKey(), entry.getValue());
            }
        });
        return base;
    }

    String value(String key) {
        return data.path(key).asText("");
    }

    ObjectNode cacheIdentity() {
        return data;
    }

    int maxPages(Integer configured) {
        return value("nextSelector").isBlank() && value("pageParameter").isBlank() ? 1
                : Math.clamp(configured == null ? data.path("maxPages").asInt(1) : configured, 1, 50);
    }

    URI firstPage(String url, String query) {
        URI base = URI.create(url);
        String path = value("listingPath");
        String current = base.getRawPath();
        if (!path.isBlank() && (current == null || current.isEmpty() || current.equals("/")
                || current.equals(value("homePath")) || current.equals(value("homePath") + "/"))) {
            url = base.getScheme() + "://" + base.getRawAuthority() + path
                    + (base.getRawQuery() == null ? "" : "?" + base.getRawQuery());
        }
        var parameters = queryParameters(query);
        String pageParameter = value("pageParameter");
        if (!pageParameter.isBlank()) parameters.put(pageParameter, data.path("includeFirstPage").asBoolean()
                ? Integer.toString(firstPageNumber()) : null);
        return listingUrl(url, "/", parameters);
    }

    URI nextPage(Element document, URI current, URI first, String query, int currentPageIndex) {
        Element link = select(document, value("nextSelector"));
        var parameters = queryParameters(query);
        if (link == null) {
            String pageParameter = value("pageParameter");
            if (pageParameter.isBlank()) return null;
            parameters.put(pageParameter, Integer.toString(firstPageNumber() + currentPageIndex));
            return listingUrl(first.toString(), "/", parameters);
        }
        URI next = resolve(current, link.attr("href"));
        if (next == null || !first.getScheme().equalsIgnoreCase(next.getScheme())
                || !first.getHost().equalsIgnoreCase(next.getHost()) || first.getPort() != next.getPort()
                || !first.getPath().equals(next.getPath())) return null;
        return listingUrl(next.toString(), "/", parameters);
    }

    private int firstPageNumber() {
        return Math.clamp(data.path("firstPage").asInt(1), 0, Integer.MAX_VALUE - 50);
    }

    private Map<String, String> queryParameters(String query) {
        var parameters = new LinkedHashMap<String, String>();
        String parameter = value("queryParameter");
        if (!parameter.isBlank()) parameters.put(parameter, query.isBlank() ? null : query);
        return parameters;
    }

    Link link(Element card, URI base) {
        String anchorSelector = value("anchorSelector");
        Element anchor = anchorSelector.isBlank() ? card : select(card, anchorSelector);
        URI uri = resolve(base, anchor == null ? "" : anchor.attr("href"));
        if (uri == null) return null;
        var hosts = data.path("allowedHosts");
        if (hosts.isMissingNode()) {
            if (!uri.getHost().equalsIgnoreCase(base.getHost())) return null;
        } else {
            boolean allowed = false;
            for (var host : hosts) allowed |= uri.getHost().equalsIgnoreCase(host.asText());
            if (!allowed) return null;
        }
        var matcher = vacancyPath.matcher(uri.getPath());
        if (!matcher.matches()) return null;
        String idParameter = value("idQueryParameter");
        String canonical = uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath();
        if (idParameter.isBlank()) {
            String id = matcher.group(1);
            return id == null || id.isBlank() ? null : new Link(id, URI.create(canonical).toASCIIString());
        }
        String id = null;
        if (uri.getRawQuery() == null) return null;
        for (String parameter : uri.getRawQuery().split("&")) {
            if (!parameter.startsWith(idParameter + "=")) continue;
            String value = parameter.substring(idParameter.length() + 1);
            if (id != null || !value.matches("[A-Za-z0-9_-]+")) return null;
            id = value;
        }
        return id == null ? null : new Link(id, URI.create(canonical + "?" + idParameter + "=" + id).toASCIIString());
    }

    private static URI resolve(URI base, String href) {
        if (href.isBlank() || href.startsWith("#")) return null;
        try {
            URI resolved = base.resolve(href.startsWith("?") ? base.getRawPath() + href : href).normalize();
            return resolved.getHost() != null && resolved.getUserInfo() == null
                    && ("https".equalsIgnoreCase(resolved.getScheme()) || "http".equalsIgnoreCase(resolved.getScheme())) ? resolved : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    String field(Element card, String name) {
        var rule = data.path("fields").path(name);
        if (rule.isMissingNode()) return "";
        String selector = selector(rule);
        Element node = selector.isBlank() ? card : select(card, selector);
        String attribute = rule.path("attribute").asText("");
        return attribute.isBlank() ? text(node) : node == null ? "" : normalize(node.attr(attribute));
    }

    Instant date(String value) {
        Instant iso = firstDate(value);
        if (iso != null || value.isBlank()) return iso;
        for (var format : dateFormats) {
            try {
                return instantDate(LocalDate.parse(value, format).toString());
            } catch (DateTimeParseException ignored) {
                // Форматы проверяются по порядку.
            }
        }
        return null;
    }

    private static Instant firstDate(String value) {
        Instant instant = instant(value);
        return instant != null ? instant : instantDate(value);
    }

    private static String selector(JsonNode rule) {
        return rule.isTextual() ? rule.asText() : rule.path("selector").asText("");
    }

    private static void validateSelector(String selector) {
        if (!selector.isBlank()) QueryParser.parse(selector);
    }

    private static Element select(Element element, String css) {
        return css.isBlank() ? null : element.selectFirst(css);
    }
}
