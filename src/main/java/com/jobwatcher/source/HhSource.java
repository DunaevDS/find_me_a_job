package com.jobwatcher.source;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobwatcher.config.AppConfig.HttpSettings;
import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.Vacancy;
import org.jsoup.Jsoup;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static com.jobwatcher.source.SourceSupport.*;

public final class HhSource implements VacancySource {
    private static final String SOURCE = "hh";
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final Transport transport;
    private final Consumer<String> log;
    private final Clock clock;
    private final Map<AreaDirectory, Map<String, String>> areas = new ConcurrentHashMap<>();
    private final ReentrantLock areasLock = new ReentrantLock();
    private final AtomicReference<Instant> apiBlockedUntil = new AtomicReference<>(Instant.MIN);

    public HhSource(HttpClient client, Consumer<String> log) {
        this(httpTransport(client), log);
    }

    public HhSource(HttpClient client, Consumer<String> log, HttpSettings settings) {
        this(httpTransport(client, settings), log);
    }

    HhSource(Transport transport, Consumer<String> log) {
        this(transport, log, Clock.systemUTC());
    }

    HhSource(Transport transport, Consumer<String> log, Clock clock) {
        this.transport = transport;
        this.log = log;
        this.clock = clock;
    }

    @Override
    public List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException {
        SourceTemplate template = SourceTemplate.load(SOURCE, site.templatesDir());
        String areaId = site.areaId() == null ? null : site.areaId().toString();
        String apiUserAgent = first(userAgent, template.value("api.userAgent"));
        Pattern idPattern = template.pattern("regex.apiId");
        if (areaId == null && !normalize(site.area()).isEmpty()) {
            try {
                areaId = resolveArea(site.area(), apiUserAgent, site.timeoutSeconds(), template, idPattern);
            } catch (IOException ex) {
                throw new IOException("HH: не удалось определить регион «" + site.area() + "»: " + ex.getMessage(), ex);
            }
        }
        IOException apiFailure = null;
        if (!apiBlocked()) {
            try {
                return searchApi(query, apiUserAgent, areaId, template.maxPages(site), site.timeoutSeconds(),
                        template, idPattern);
            } catch (IOException ex) {
                apiFailure = ex;
                if (!cooldownFailure(ex)) log.accept("HH API: " + ex.getMessage() + "; переключение на HTML");
            }
        }

        try {
            Map<String, String> parameters = template.parameters("search.parameters");
            parameters.put(template.value("search.queryParam"), query);
            if (areaId != null) parameters.put(template.value("search.areaParam"), areaId);
            return HhMarkup.search(site, query, first(site.url(), template.value("search.baseUrl")), parameters,
                    SOURCE, template, "HH HTML", transport, log);
        } catch (IOException ex) {
            if (apiFailure != null && apiFailure != ex) ex.addSuppressed(apiFailure);
            throw ex;
        }
    }

    private String resolveArea(String area, String userAgent, Integer timeoutSeconds, SourceTemplate template,
                               Pattern idPattern) throws IOException, InterruptedException {
        String key = areaKey(area);
        AreaDirectory directory = new AreaDirectory(URI.create(template.value("api.regionsUrl")), idPattern.pattern());
        Map<String, String> cached = areas.get(directory);
        if (cached == null) {
            areasLock.lockInterruptibly();
            try {
                cached = areas.get(directory);
                if (cached == null) {
                    JsonNode tree = apiGet(directory.uri(), userAgent, timeoutSeconds, 0);
                    Map<String, String> index = new LinkedHashMap<>();
                    indexAreas(tree, index, idPattern);
                    if (index.isEmpty()) throw new IOException("Пустой или некорректный справочник регионов HH");
                    cached = Map.copyOf(index);
                    areas.put(directory, cached);
                }
            } finally {
                areasLock.unlock();
            }
        }
        String result = cached.get(key);
        if (result == null) throw new IOException("Регион не найден в справочнике HH: " + area);
        return result;
    }

    private record AreaDirectory(URI uri, String idRegex) { }

    private static void indexAreas(JsonNode nodes, Map<String, String> index, Pattern idPattern) {
        if (!nodes.isArray()) return;
        for (JsonNode node : nodes) {
            String id = node.path("id").asText();
            String name = areaKey(jsonText(node.path("name")));
            if (!name.isEmpty() && idPattern.matcher(id).matches()) index.putIfAbsent(name, id);
            indexAreas(node.path("areas"), index, idPattern);
        }
    }

    private static String areaKey(String area) {
        return normalize(area).toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    private JsonNode apiGet(URI uri, String userAgent, Integer timeoutSeconds, int collected)
            throws IOException, InterruptedException {
        Instant previousBlock = apiBlockedUntil.get();
        if (clock.instant().isBefore(previousBlock)) throw new ApiCooldownException();
        Response response;
        try {
            response = get(transport, uri, userAgent, "application/json", timeoutSeconds);
        } catch (HttpStatusException ex) {
            if (ex.statusCode() == 403) handleApiForbidden(uri, collected, previousBlock);
            throw ex;
        }
        JsonNode node = JSON.readTree(response.body());
        if (node == null || node.isNull() || node.hasNonNull("errors")) {
            throw new IOException("Пустой или некорректный ответ HH API");
        }
        return node;
    }

    private boolean apiBlocked() {
        return clock.instant().isBefore(apiBlockedUntil.get());
    }

    private void handleApiForbidden(URI uri, int collected, Instant previousBlock) {
        long pauseSeconds = transport.settings().hhApiPauseSeconds();
        // Запоздалый 403 от уже отправленного запроса не продлевает начатую паузу.
        if (!apiBlockedUntil.compareAndSet(previousBlock, clock.instant().plusSeconds(pauseSeconds))) return;
        String partial = collected == 0 ? "" : "; возвращаем собранные вакансии: " + collected;
        log.accept("HH API: HTTP 403 (" + uri + "); запросы к API приостановлены на " + pauseSeconds + " с" + partial);
    }

    private static boolean cooldownFailure(IOException ex) {
        return ex instanceof ApiCooldownException || ex instanceof HttpStatusException status && status.statusCode() == 403;
    }

    private static final class ApiCooldownException extends IOException {
        ApiCooldownException() {
            super("Запросы к HH API приостановлены после HTTP 403");
        }
    }

    private List<Vacancy> searchApi(String query, String userAgent, String areaId, int maxPages, Integer timeoutSeconds,
                                    SourceTemplate template, Pattern idPattern)
            throws IOException, InterruptedException {
        Map<String, Vacancy> result = new LinkedHashMap<>();
        Map<String, String> parameters = template.parameters("api.parameters");
        parameters.put(template.value("api.queryParam"), query);
        parameters.put(template.value("api.areaParam"), areaId);
        parameters.put(template.value("api.pageSizeParam"), Integer.toString(template.number("api.pageSize", 50)));
        String pageParam = template.value("api.pageParam");
        String vacanciesUrl = template.value("api.url");
        int firstPage = template.number("api.firstPage", 0);
        boolean malformedCards = false;
        for (int offset = 0; offset < maxPages; offset++) {
            long page = firstPage + (long) offset;
            parameters.put(pageParam, Long.toString(page));
            URI uri = listingUrl(vacanciesUrl, "/", parameters);
            try {
                JsonNode response = apiGet(uri, userAgent, timeoutSeconds, result.size());
                JsonNode items = apiField(response, template, "items");
                if (!items.isArray()) throw new IOException("Ответ не содержит массив items");
                JsonNode returnedPage = apiField(response, template, "page");
                if (!returnedPage.isMissingNode() && (!pageNumber(returnedPage) || returnedPage.intValue() != page)) {
                    throw new IOException("Ответ содержит неожиданный номер страницы");
                }
                JsonNode pages = apiField(response, template, "pages");
                if (!pages.isMissingNode() && (!pageNumber(pages) || (pages.intValue() <= offset
                        && !(offset == 0 && pages.intValue() == 0 && items.isEmpty())))) {
                    throw new IOException("Некорректное число страниц");
                }
                if (items.isEmpty()) break;

                int before = result.size();
                boolean validCard = false;
                int card = 0;
                for (JsonNode item : items) {
                    card++;
                    Vacancy vacancy = apiVacancy(item, query, template, idPattern);
                    if (vacancy == null) {
                        malformedCards = true;
                        log.accept("HH API: пропущена некорректная вакансия №" + card + " (" + uri + ")");
                        continue;
                    }
                    validCard = true;
                    result.putIfAbsent(vacancy.externalId(), vacancy);
                }
                if (validCard && result.size() == before) throw new IOException("Страница повторяет предыдущие результаты");
                if (!pages.isMissingNode() && offset + 1 >= pages.intValue()) break;
            } catch (IOException ex) {
                if (result.isEmpty()) throw ex;
                if (!cooldownFailure(ex)) {
                    log.accept("HH API: " + ex.getMessage() + " (" + uri + "); возвращаем собранные вакансии");
                }
                break;
            }
        }
        if (result.isEmpty() && malformedCards) throw new IOException("Ответ содержит только некорректные вакансии");
        return List.copyOf(result.values());
    }

    private static boolean pageNumber(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt();
    }

    private static JsonNode apiField(JsonNode context, SourceTemplate template, String field) {
        return context.at(template.value("api.paths." + field));
    }

    private static Vacancy apiVacancy(JsonNode item, String query, SourceTemplate template, Pattern idPattern) {
        JsonNode itemId = apiField(item, template, "id");
        if (!itemId.isTextual() && !itemId.isIntegralNumber()) return null;
        String id = itemId.asText();
        String title = jsonText(apiField(item, template, "title"));
        if (!idPattern.matcher(id).matches() || title.isEmpty()) return null;
        String publicUrl = template.value("link.baseUrl");
        var link = template.vacancyLink(publicUrl, jsonText(apiField(item, template, "url")));
        if (link == null || !link.id().equals(id)) {
            link = template.vacancyLink(publicUrl, template.value("link.fallbackPathPrefix") + id);
            if (link == null || !link.id().equals(id)) return null;
        }
        String metadata = Jsoup.parse(jsonText(apiField(item, template, "requirement")) + " "
                + jsonText(apiField(item, template, "responsibility"))).text();
        return new Vacancy(SOURCE, id, title, jsonText(apiField(item, template, "company")),
                first(apiSalary(apiField(item, template, "salaryRange")), apiSalary(apiField(item, template, "salary"))),
                jsonText(apiField(item, template, "city")), instant(jsonText(apiField(item, template, "publishedAt"))), link.url(), query,
                Levels.detect(title, metadata), "");
    }

    private static String jsonText(JsonNode node) {
        return node.isTextual() ? normalize(node.textValue()) : "";
    }

    private static String apiSalary(JsonNode salary) {
        JsonNode from = salary.path("from");
        JsonNode to = salary.path("to");
        if (!from.isNumber() && !to.isNumber()) return "";
        String range;
        if (!from.isNumber()) range = "до " + to.asText();
        else if (!to.isNumber()) range = "от " + from.asText();
        else if (from.decimalValue().compareTo(to.decimalValue()) == 0) range = from.asText();
        else range = from.asText() + " – " + to.asText();
        String currency = switch (jsonText(salary.path("currency"))) {
            case "RUR", "RUB" -> "₽";
            default -> jsonText(salary.path("currency"));
        };
        return normalize(range + " " + currency);
    }

    public static List<Vacancy> parseHtml(String html, String baseUrl, String query) {
        return HhMarkup.parseHtml(html, baseUrl, query, SOURCE, SourceTemplate.builtin(SOURCE));
    }
}
