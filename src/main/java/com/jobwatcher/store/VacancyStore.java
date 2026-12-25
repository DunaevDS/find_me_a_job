package com.jobwatcher.store;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.model.Vacancy;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class VacancyStore {
    private static final String CSV_HEADER = "Источник;Категория;Новое;Название;Компания;Зарплата;Город;"
            + "Дата публикации;Запрос;Уровень;Ссылка;Впервые найдено;Последний раз найдено;Отправлено в";
    private static final TypeReference<List<PersistedVacancy>> JSON_TYPE = new TypeReference<>() {};
    private static final Object[] JVM_LOCKS = new Object[64];

    static {
        Arrays.setAll(JVM_LOCKS, index -> new Object());
    }

    private final Path dataDir;
    private final ObjectMapper mapper;
    private final String defaultCategory;
    private final Map<String, String> categoryLabels;

    public VacancyStore(Path dataDir) {
        this(dataDir, "java", Map.of("java", "Java"));
    }

    public VacancyStore(Path dataDir, String defaultCategory, Map<String, String> categoryLabels) {
        this.dataDir = Objects.requireNonNull(dataDir, "dataDir");
        if (isBlank(defaultCategory)) {
            throw new IllegalArgumentException("defaultCategory не должна быть пустой");
        }
        this.defaultCategory = defaultCategory;
        this.categoryLabels = Map.copyOf(categoryLabels);
        this.mapper = ConfigLoader.mapper();
    }

    public List<StoredVacancy> load() throws IOException {
        return withLock(this::loadUnlocked);
    }

    private List<StoredVacancy> loadUnlocked(Path dir) throws IOException {
        Path jsonPath = dir.resolve("vacancies.json");
        try (var input = Files.newInputStream(jsonPath)) {
            List<PersistedVacancy> records = mapper.readValue(input, JSON_TYPE);
            if (records == null || records.stream().anyMatch(Objects::isNull)) {
                throw new IOException("Некорректное содержимое " + jsonPath + ": ожидается массив вакансий");
            }
            var keys = new LinkedHashSet<String>();
            for (PersistedVacancy record : records) {
                validateIdentity(record.source(), record.externalId(), record.key(), jsonPath.toString());
                if (!keys.add(record.key())) {
                    throw new IOException("Повторяющийся ключ вакансии в " + jsonPath + ": " + record.key());
                }
            }
            return records.stream().map(record -> record.toStored(defaultCategory)).toList();
        } catch (NoSuchFileException e) {
            return List.of();
        }
    }

    public MergeResult merge(List<Vacancy> found, Instant now) throws IOException {
        Objects.requireNonNull(found, "found");
        Objects.requireNonNull(now, "now");
        return withLock(dir -> mergeUnlocked(dir, found, now));
    }

    private MergeResult mergeUnlocked(Path dir, List<Vacancy> found, Instant now) throws IOException {
        var vacancies = new LinkedHashMap<String, StoredVacancy>();
        for (StoredVacancy stored : loadUnlocked(dir)) {
            vacancies.put(stored.vacancy().key(), stored);
        }

        var newKeys = new LinkedHashSet<String>();
        for (Vacancy vacancy : found) {
            if (vacancy == null) {
                throw new IOException("Новая выборка содержит null вместо вакансии");
            }
            String key = vacancy.key();
            validateIdentity(vacancy.source(), vacancy.externalId(), key, "новая выборка");
            StoredVacancy previous = vacancies.get(key);
            if (previous == null) {
                newKeys.add(key);
                Vacancy categorized = isBlank(vacancy.category()) ? vacancy.withCategory(defaultCategory) : vacancy;
                vacancies.put(key, new StoredVacancy(categorized, now, now, true));
            } else {
                Vacancy old = previous.vacancy();
                if (!old.source().equals(vacancy.source()) || !old.externalId().equals(vacancy.externalId())) {
                    throw new IOException("Один ключ соответствует разным source/externalId: " + key);
                }
                Instant lastSeen = previous.lastSeenAt();
                Instant latest = lastSeen != null && lastSeen.isAfter(now) ? lastSeen : now;
                vacancies.put(key, new StoredVacancy(mergeFields(old, vacancy), previous.firstSeenAt(), latest,
                        previous.isNew(), previous.notifiedChannels()));
            }
        }

        List<StoredVacancy> merged = List.copyOf(vacancies.values());
        List<Vacancy> newlyFound = newKeys.stream().map(key -> vacancies.get(key).vacancy()).toList();
        return new MergeResult(merged, newlyFound, save(dir, merged));
    }

    public MarkViewedResult markViewedWithResult(Collection<String> keys) throws IOException {
        return setViewed(keys, true);
    }

    public MarkViewedResult setViewed(Collection<String> keys, boolean viewed) throws IOException {
        Set<String> selectedKeys = Set.copyOf(keys);
        boolean isNew = !viewed;
        return withLock(dir -> {
            List<StoredVacancy> current = loadUnlocked(dir);
            if (selectedKeys.isEmpty()) return new MarkViewedResult(current, 0, null);

            var updated = new ArrayList<StoredVacancy>(current.size());
            int markedCount = 0;
            for (StoredVacancy stored : current) {
                if (stored.isNew() != isNew && selectedKeys.contains(stored.vacancy().key())) {
                    updated.add(new StoredVacancy(stored.vacancy(), stored.firstSeenAt(), stored.lastSeenAt(), isNew,
                            stored.notifiedChannels()));
                    markedCount++;
                } else {
                    updated.add(stored);
                }
            }
            if (markedCount == 0) return new MarkViewedResult(current, 0, null);

            List<StoredVacancy> saved = List.copyOf(updated);
            return new MarkViewedResult(saved, markedCount, save(dir, saved));
        });
    }

    public MarkNotifiedResult markNotified(Collection<String> keys, String channelId) throws IOException {
        Set<String> selectedKeys = Set.copyOf(keys);
        if (isBlank(channelId)) {
            throw new IllegalArgumentException("channelId не должен быть пустым");
        }
        return withLock(dir -> {
            List<StoredVacancy> current = loadUnlocked(dir);
            if (selectedKeys.isEmpty()) return new MarkNotifiedResult(current, 0, null);

            var notified = new ArrayList<StoredVacancy>(current.size());
            int markedCount = 0;
            for (StoredVacancy stored : current) {
                if (selectedKeys.contains(stored.vacancy().key()) && !stored.notifiedChannels().contains(channelId)) {
                    var channels = new LinkedHashSet<>(stored.notifiedChannels());
                    channels.add(channelId);
                    notified.add(new StoredVacancy(stored.vacancy(), stored.firstSeenAt(), stored.lastSeenAt(),
                            stored.isNew(), channels));
                    markedCount++;
                } else {
                    notified.add(stored);
                }
            }
            if (markedCount == 0) return new MarkNotifiedResult(current, 0, null);

            List<StoredVacancy> updated = List.copyOf(notified);
            return new MarkNotifiedResult(updated, markedCount, save(dir, updated));
        });
    }

    private <T> T withLock(StoreOperation<T> operation) throws IOException {
        Files.createDirectories(dataDir);
        Path realDir = dataDir.toRealPath();
        Object jvmLock = JVM_LOCKS[Math.floorMod(realDir.hashCode(), JVM_LOCKS.length)];
        synchronized (jvmLock) {
            try (var channel = FileChannel.open(realDir.resolve(".lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                return operation.run(realDir);
            }
        }
    }

    private static void validateIdentity(String source, String externalId, String key, String location)
            throws IOException {
        if (isBlank(source) || isBlank(externalId) || isBlank(key) || !key.equals(source + ":" + externalId)) {
            throw new IOException("Некорректные source, externalId или key вакансии: " + location);
        }
    }

    private static Vacancy mergeFields(Vacancy old, Vacancy incoming) {
        String level = incoming.level();
        String oldLevel = old.level();
        if (isBlank(level) || (isLevelPlaceholder(level) && !isBlank(oldLevel) && !isLevelPlaceholder(oldLevel))) {
            level = oldLevel;
        }
        return new Vacancy(incoming.source(), incoming.externalId(),
                keepIfBlank(incoming.title(), old.title()), keepIfBlank(incoming.company(), old.company()),
                keepIfBlank(incoming.salary(), old.salary()), keepIfBlank(incoming.city(), old.city()),
                incoming.publishedAt() == null ? old.publishedAt() : incoming.publishedAt(),
                keepIfBlank(incoming.url(), old.url()),
                isBlank(old.query()) ? keepIfBlank(incoming.query(), old.query()) : old.query(),
                level,
                keepIfBlank(incoming.skills(), old.skills()), old.category());
    }

    private static boolean isLevelPlaceholder(String level) {
        return "—".equals(level.strip());
    }

    private static String keepIfBlank(String incoming, String old) {
        return isBlank(incoming) ? old : incoming;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String save(Path dir, List<StoredVacancy> vacancies) throws IOException {
        writeReplacement(dir.resolve("vacancies.json"), "vacancies-json-", true, temp -> mapper.writerWithDefaultPrettyPrinter()
                .writeValue(temp.toFile(), vacancies.stream().map(PersistedVacancy::fromStored).toList()));
        // JSON уже обновлён; сбой экспорта не отменяет сохранение истории.
        Path csvPath = dir.resolve("vacancies.csv");
        try {
            writeReplacement(csvPath, "vacancies-csv-", false, temp -> writeCsv(temp, vacancies));
            return null;
        } catch (IOException | SecurityException e) {
            return "Не удалось обновить CSV " + csvPath + ": " + e;
        }
    }

    private static void writeReplacement(Path target, String prefix, boolean atomicRequired, TempFileWriter writer)
            throws IOException {
        Path temp = Files.createTempFile(target.getParent(), prefix, ".tmp");
        try {
            writer.write(temp);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                if (atomicRequired) {
                    throw e;
                }
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | RuntimeException cleanupError) {
                e.addSuppressed(cleanupError);
            }
            throw e;
        }
    }

    private void writeCsv(Path path, List<StoredVacancy> vacancies) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write('\uFEFF');
            writer.write(CSV_HEADER);
            writer.write("\r\n");
            for (StoredVacancy stored : vacancies) {
                Vacancy vacancy = stored.vacancy();
                String categoryLabel = categoryLabels.getOrDefault(vacancy.category(), vacancy.category());
                writeCsvRow(writer, vacancy.source(), categoryLabel, stored.isNew() ? "Да" : "Нет", vacancy.title(),
                        vacancy.company(), vacancy.salary(), vacancy.city(), vacancy.publishedAt(), vacancy.query(),
                        vacancy.level(), vacancy.url(), stored.firstSeenAt(), stored.lastSeenAt(),
                        String.join(", ", sortedChannels(stored)));
            }
        }
    }

    private static List<String> sortedChannels(StoredVacancy stored) {
        return stored.notifiedChannels().stream().sorted().toList();
    }

    private static void writeCsvRow(BufferedWriter writer, Object... cells) throws IOException {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                writer.write(';');
            }
            String cell = Objects.toString(cells[i], "");
            // Excel не должен исполнять формулы из текста вакансий.
            String stripped = cell.stripLeading();
            if (!stripped.isEmpty() && "=+-@".indexOf(stripped.charAt(0)) >= 0) {
                cell = "'" + cell;
            }
            if (cell.indexOf(';') >= 0 || cell.indexOf('"') >= 0 || cell.indexOf('\r') >= 0 || cell.indexOf('\n') >= 0) {
                writer.write('"');
                writer.write(cell.replace("\"", "\"\""));
                writer.write('"');
            } else {
                writer.write(cell);
            }
        }
        writer.write("\r\n");
    }

    @FunctionalInterface
    private interface StoreOperation<T> {
        T run(Path dir) throws IOException;
    }

    @FunctionalInterface
    private interface TempFileWriter {
        void write(Path path) throws IOException;
    }

    /** csvWarning равен null, если CSV успешно обновлён. */
    public record MergeResult(List<StoredVacancy> vacancies, List<Vacancy> newlyFound, String csvWarning) {
        public MergeResult(List<StoredVacancy> vacancies, List<Vacancy> newlyFound) {
            this(vacancies, newlyFound, null);
        }
    }

    /** csvWarning равен null, если CSV успешно обновлён или не требовал обновления. */
    public record MarkViewedResult(List<StoredVacancy> vacancies, int markedCount, String csvWarning) {}

    /** csvWarning равен null, если CSV успешно обновлён или не требовал обновления. */
    public record MarkNotifiedResult(List<StoredVacancy> vacancies, int markedCount, String csvWarning) {}

    private record PersistedVacancy(String key, String source, String externalId, String title, String company, String salary,
                                    String city, Instant publishedAt, String url, String query, String level,
                                    String skills, Instant firstSeenAt, Instant lastSeenAt,
                                    @JsonProperty("isNew") boolean isNew, String category,
                                    @JsonSetter(contentNulls = Nulls.FAIL) List<String> notifiedChannels) {
        static PersistedVacancy fromStored(StoredVacancy stored) {
            Vacancy vacancy = stored.vacancy();
            return new PersistedVacancy(vacancy.key(), vacancy.source(), vacancy.externalId(), vacancy.title(), vacancy.company(),
                    vacancy.salary(), vacancy.city(), vacancy.publishedAt(), vacancy.url(), vacancy.query(),
                    vacancy.level(), vacancy.skills(), stored.firstSeenAt(), stored.lastSeenAt(), stored.isNew(),
                    vacancy.category(), sortedChannels(stored));
        }

        StoredVacancy toStored(String defaultCategory) {
            return new StoredVacancy(new Vacancy(source, externalId, title, company, salary, city, publishedAt, url,
                    query, level, skills, keepIfBlank(category, defaultCategory)), firstSeenAt, lastSeenAt, isNew,
                    notifiedChannels == null ? Set.of() : Set.copyOf(notifiedChannels));
        }
    }
}
