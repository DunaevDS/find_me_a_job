package com.jobwatcher.config;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class CompaniesConfigLoader {
    private static final Map<Path, Cached> CACHE = new HashMap<>();
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]*");

    private CompaniesConfigLoader() { }

    public record Company(String id, String name, String sector, boolean enabled, String template, String url,
                          Integer maxPages, String note) { }

    public static synchronized List<Company> load(Path path) throws IOException {
        if (path == null) throw new IOException("Не задан файл каталога компаний");
        Path file = path.toAbsolutePath().normalize();
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class);
            if (!attributes.isRegularFile() || !Files.isReadable(file)) {
                throw new IOException("Ожидается доступный для чтения обычный файл");
            }
            var stamp = new FileStamp(attributes.lastModifiedTime(), attributes.size(), attributes.fileKey());
            var cached = CACHE.get(file);
            if (cached != null && cached.stamp().equals(stamp)) return cached.companies();

            List<Company> companies;
            try (var stream = Files.newInputStream(file)) {
                var root = ConfigLoader.readYamlObject(stream, "проверьте синтаксис YAML и корневой объект");
                companies = readCompanies(root.path("companies"));
            }
            CACHE.put(file, new Cached(stamp, companies));
            return companies;
        } catch (IOException ex) {
            CACHE.remove(file);
            throw new IOException("Не удалось загрузить каталог компаний " + file + ": " + ex.getMessage());
        }
    }

    private static List<Company> readCompanies(JsonNode entries) throws IOException {
        if (!entries.isArray()) throw new IOException("companies: ожидается массив");
        var companies = new ArrayList<Company>();
        var ids = new HashSet<String>();
        for (int i = 0; i < entries.size(); i++) {
            JsonNode company = entries.get(i);
            String field = "companies[" + i + "]";
            if (!company.isObject()) throw new IOException(field + ": ожидается объект");

            String id = text(company, "id", field, true);
            if (!ID.matcher(id).matches()) throw new IOException(field + ".id: допустимы латиница, цифры, дефис и подчёркивание");
            if (!ids.add(id)) throw new IOException(field + ".id: повторяющийся идентификатор");
            JsonNode enabledValue = company.path("enabled");
            if (!enabledValue.isMissingNode() && !enabledValue.isBoolean()) {
                throw new IOException(field + ".enabled: ожидается true или false");
            }
            boolean enabled = enabledValue.asBoolean(true);
            String name = text(company, "name", field, enabled);
            String sector = text(company, "sector", field, false);
            String template = text(company, "template", field, enabled);
            String url = text(company, "url", field, enabled);
            if (enabled && !ConfigLoader.isHttpUrl(url)) {
                throw new IOException(field + ".url: ожидается HTTP(S) URL");
            }
            JsonNode pages = company.path("maxPages");
            Integer maxPages = null;
            if (!pages.isMissingNode() && !pages.isNull()) {
                if (!pages.isIntegralNumber() || !pages.canConvertToInt() || pages.intValue() < 1 || pages.intValue() > 50) {
                    throw new IOException(field + ".maxPages: ожидается целое число 1..50");
                }
                maxPages = pages.intValue();
            }
            companies.add(new Company(id, name, sector, enabled, template, url, maxPages,
                    text(company, "note", field, false)));
        }
        return List.copyOf(companies);
    }

    private static String text(JsonNode company, String name, String field, boolean required) throws IOException {
        JsonNode node = company.path(name);
        if (!node.isMissingNode() && !node.isNull() && !node.isTextual()) {
            throw new IOException(field + "." + name + ": ожидается строка");
        }
        String value = node.textValue();
        if (value != null && !value.isBlank()) return value.strip();
        if (required) throw new IOException(field + "." + name + ": ожидается непустая строка");
        return null;
    }

    private record FileStamp(FileTime modified, long size, Object key) { }
    private record Cached(FileStamp stamp, List<Company> companies) { }
}
