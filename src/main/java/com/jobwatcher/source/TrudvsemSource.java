package com.jobwatcher.source;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static com.jobwatcher.source.SourceSupport.*;

public final class TrudvsemSource implements VacancySource {
    private static final String SOURCE = "trudvsem";
    private static final String LABEL = "Работа России API";
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final Transport transport;
    private final Consumer<String> log;

    public TrudvsemSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public TrudvsemSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    TrudvsemSource(Transport transport, Consumer<String> log) {
        this.transport = transport;
        this.log = log;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        String region = normalize(site.region());
        if (region.isEmpty()) throw new IOException(LABEL + ": укажите код региона (region)");
        int pageSize = template.number("api.pageSize", 100);
        String offsetParam = template.value("api.pageParam");
        Map<String, String> parameters = template.parameters("api.parameters");
        parameters.put(template.value("api.queryParam"), query);
        parameters.put(template.value("api.pageSizeParam"), Integer.toString(pageSize));
        Map<String, Vacancy> result = new LinkedHashMap<>();
        int maxPages = template.maxPages(site);
        int firstPage = template.number("api.firstPage", 0);
        for (int offset = 0; offset < maxPages; offset++) {
            // API считает offset номером страницы, а не количеством пропущенных вакансий.
            parameters.put(offsetParam, Long.toString(firstPage + (long) offset));
            URI uri = listingUrl(template.value("api.url"), "/", parameters);
            try {
                Response response = get(transport, uri, first(userAgent, template.value("api.userAgent")), "application/json",
                        site.timeoutSeconds());
                Page page = parsePage(response.body(), region, query, template,
                        index -> log.accept(LABEL + ": пропущена некорректная вакансия №" + index + " (" + uri + ")"));
                for (Vacancy vacancy : page.vacancies()) result.putIfAbsent(vacancy.externalId(), vacancy);
                if (page.rawCount() == 0 || (page.total() != null
                        ? (offset + 1L) * pageSize >= page.total() : page.rawCount() < pageSize)) break;
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                log.accept(LABEL + ": " + ex.getMessage() + " (" + uri + "); возвращаем собранные вакансии");
                break;
            }
        }
        return List.copyOf(result.values());
    }

    public static List<Vacancy> parseJson(String json, String region, String query) throws IOException {
        return parsePage(json, normalize(region), query, SourceTemplate.builtin(SOURCE), index -> { }).vacancies();
    }

    private static Page parsePage(String json, String region, String query, SourceTemplate template,
                                  Consumer<Integer> warnBroken)
            throws IOException {
        JsonNode root = JSON.readTree(json);
        if (root == null || !root.isObject()) throw new IOException(LABEL + ": некорректный JSON-ответ");
        JsonNode status = field(root, template, "status");
        JsonNode error = field(root, template, "error");
        if ((!status.isMissingNode() && !"200".equals(status.asText())) || (!error.isMissingNode() && !error.isNull())) {
            throw new IOException(LABEL + ": API вернул ошибку");
        }
        Long total = parseTotal(field(root, template, "total"));
        JsonNode items = field(root, template, "items");
        // При нулевой выдаче API может не прислать массив.
        if (Long.valueOf(0).equals(total) && (items.isMissingNode() || items.isNull())
                && "200".equals(status.asText())) {
            return new Page(0, total, List.of());
        }
        if (!items.isArray()) throw new IOException(LABEL + ": ответ не содержит массив results.vacancies");

        Map<String, Vacancy> result = new LinkedHashMap<>();
        int broken = 0;
        for (int i = 0; i < items.size(); i++) {
            JsonNode item = field(items.get(i), template, "item");
            String code = scalar(field(item, template, "regionCode"));
            String title = jsonText(field(item, template, "title"));
            String id = jsonText(field(item, template, "id"));
            Link link = template.vacancyLink(template.value("link.baseUrl"),
                    first(jsonText(field(item, template, "url")), jsonText(field(item, template, "alternateUrl"))));
            if (code.isEmpty() || title.isEmpty() || link == null || !link.id().equals(id)) {
                broken++;
                warnBroken.accept(i + 1);
                continue;
            }
            if (!region.isEmpty() && !region.equals(code)) continue;

            String skills = skills(field(item, template, "skills"));
            Vacancy vacancy = new Vacancy(SOURCE, id, title, jsonText(field(item, template, "company")),
                    salary(item, template), first(address(item, template), jsonText(field(item, template, "regionName"))),
                    instantDate(jsonText(field(item, template, "publishedAt"))), link.url(), query,
                    Levels.detect(title, jsonText(field(item, template, "requirements")), jsonText(field(item, template, "duty")), skills), skills);
            result.putIfAbsent(id, vacancy);
        }
        if (broken > 0 && broken == items.size()) throw new IOException(LABEL + ": ответ содержит только некорректные вакансии");
        return new Page(items.size(), total, List.copyOf(result.values()));
    }

    private static Long parseTotal(JsonNode node) throws IOException {
        if (node.isMissingNode()) return null;
        try {
            long total = Long.parseLong(scalar(node));
            if (total >= 0) return total;
        } catch (NumberFormatException ignored) {
            // Некорректное значение нарушает контракт пагинации.
        }
        throw new IOException(LABEL + ": некорректное значение meta.total");
    }

    private static JsonNode field(JsonNode context, SourceTemplate template, String field) {
        return context.at(template.value("paths." + field));
    }

    private static String address(JsonNode item, SourceTemplate template) {
        JsonNode entries = field(item, template, "addresses");
        if (entries.isObject()) return jsonText(field(entries, template, "location"));
        if (entries.isArray()) {
            for (JsonNode entry : entries) {
                String location = jsonText(field(entry, template, "location"));
                if (!location.isEmpty()) return location;
            }
        }
        return "";
    }

    private static String salary(JsonNode item, SourceTemplate template) {
        Pattern amountPattern = template.pattern("regex.salaryAmount");
        String min = salaryAmount(field(item, template, "salaryMin"), amountPattern);
        String max = salaryAmount(field(item, template, "salaryMax"), amountPattern);
        if (!min.isEmpty() && !max.isEmpty()) return (min.equals(max) ? min : "от " + min + " до " + max) + " ₽";
        if (!min.isEmpty()) return "от " + min + " ₽";
        if (!max.isEmpty()) return "до " + max + " ₽";

        String text = template.pattern("regex.rubleSuffix").matcher(scalar(field(item, template, "salary"))).replaceFirst("");
        return text.isEmpty() ? "" : text + " ₽";
    }

    private static String salaryAmount(JsonNode node, Pattern pattern) {
        String value = node.isNumber() ? node.asText() : jsonText(node);
        if (!pattern.matcher(value).matches()) return "";
        BigDecimal amount = new BigDecimal(value.replace(',', '.'));
        return amount.signum() > 0 ? amount.stripTrailingZeros().toPlainString() : "";
    }

    private static String skills(JsonNode entries) {
        if (!entries.isArray()) return "";
        var result = new LinkedHashSet<String>();
        for (JsonNode entry : entries) {
            String skill = first(jsonText(entry), jsonText(entry.path("name")));
            if (!skill.isEmpty()) result.add(skill);
        }
        return String.join(", ", result);
    }

    private static String scalar(JsonNode node) {
        return node.isIntegralNumber() ? node.asText() : jsonText(node);
    }

    private static String jsonText(JsonNode node) {
        return node.isTextual() ? normalize(node.textValue()) : "";
    }

    private record Page(int rawCount, Long total, List<Vacancy> vacancies) { }
}
