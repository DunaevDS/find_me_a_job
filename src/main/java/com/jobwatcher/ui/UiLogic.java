package com.jobwatcher.ui;

import com.jobwatcher.config.AppConfig.UiSettings;
import com.jobwatcher.config.TablePreferences;
import com.jobwatcher.core.Levels;
import com.jobwatcher.model.StoredVacancy;

import java.time.Duration;
import java.time.Instant;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

final class UiLogic {
    private UiLogic() { }

    static String formatInterval(Duration duration) {
        if (duration == null) {
            return "—";
        }
        long hours = duration.toHours();
        int minutes = duration.toMinutesPart();
        int seconds = duration.toSecondsPart();
        if (hours > 0) {
            return hours + " ч" + (minutes == 0 ? "" : " " + minutes + " мин")
                    + (seconds == 0 ? "" : " " + seconds + " с");
        }
        if (minutes > 0) {
            return minutes + " мин" + (seconds == 0 ? "" : " " + seconds + " с");
        }
        return seconds + " с";
    }

    /** Формат поля ввода: самая крупная единица, представляющая интервал без округления. */
    static String intervalEditText(Duration duration) {
        if (duration == null) return "";
        long seconds = duration.getSeconds();
        if (seconds % 86_400 == 0) return duration.toDays() + "d";
        if (seconds % 3_600 == 0) return duration.toHours() + "h";
        if (seconds % 60 == 0) return duration.toMinutes() + "m";
        return seconds + "s";
    }

    static Comparator<Instant> dateComparator() {
        return Comparator.nullsFirst(Comparator.naturalOrder());
    }

    static boolean matches(StoredVacancy row, boolean onlyNew, Set<String> categoryIds, Set<String> sourceIds) {
        return matches(row, onlyNew, categoryIds, sourceIds, Set.of());
    }

    static boolean matches(StoredVacancy row, boolean onlyNew, Set<String> categoryIds, Set<String> sourceIds,
                           Set<String> levels) {
        return matches(row, onlyNew, categoryIds, sourceIds, levels, Set.of());
    }

    static boolean matches(StoredVacancy row, boolean onlyNew, Set<String> categoryIds, Set<String> sourceIds,
                           Set<String> levels, Set<String> companies) {
        String category = row.vacancy().category();
        String source = row.vacancy().source();
        return (!onlyNew || row.isNew())
                && category != null && categoryIds.contains(category)
                && source != null && sourceIds.contains(source) && matchesLevel(row.vacancy().level(), levels)
                && matchesCompany(row.vacancy().company(), companies);
    }

    static boolean matchesCompany(String company, Set<String> selected) {
        return selected.isEmpty() || selected.contains(companyKey(company));
    }

    static List<String> companyNames(Collection<StoredVacancy> rows) {
        var collator = Collator.getInstance(Locale.forLanguageTag("ru"));
        collator.setStrength(Collator.SECONDARY);
        return rows.stream().map(row -> companyKey(row.vacancy().company())).distinct()
                .sorted(Comparator.comparing((String s) -> !s.isEmpty()).thenComparing(collator::compare)
                        .thenComparing(Comparator.naturalOrder())).toList();
    }

    private static String companyKey(String company) {
        return Objects.requireNonNullElse(company, "").strip();
    }

    static PollButton pollButton(boolean running, boolean bound) {
        return running ? new PollButton("Остановить поиск", "Остановить текущий опрос", bound, true)
                : new PollButton("Обновить список", "Перечитать конфиг и опросить выбранные источники и категории", bound, false);
    }

    record PollButton(String label, String tooltip, boolean enabled, boolean cancel) { }

    static List<String> levelCatalog(Collection<String> levelWords) {
        var catalog = new LinkedHashSet<String>();
        for (String word : levelWords) {
            String level = Levels.canonicalWord(word);
            if (level != null) catalog.add(level);
        }
        catalog.add(TablePreferences.UNGRADED);
        return List.copyOf(catalog);
    }

    static boolean matchesLevel(String level, Set<String> selected) {
        if (selected.isEmpty()) return true;
        if (level == null || level.isBlank() || "—".equals(level.strip())) return selected.contains(TablePreferences.UNGRADED);
        return selected.contains(level.strip().toLowerCase(java.util.Locale.ROOT));
    }

    static MarkAction markAction(Collection<StoredVacancy> selected) {
        // Смешанное выделение сначала отмечает новые вакансии просмотренными.
        boolean viewed = selected.isEmpty() || selected.stream().anyMatch(StoredVacancy::isNew);
        List<String> keys = selected.stream().filter(row -> row.isNew() == viewed)
                .map(row -> row.vacancy().key()).toList();
        return new MarkAction(viewed, keys);
    }

    record MarkAction(boolean viewed, List<String> keys) { }

    static String categoryLabel(String category, Map<String, String> labels) {
        return category == null || category.isBlank() ? "—" : labels.getOrDefault(category, category);
    }

    /** Пункт «Как в конфиге» добавляет представление отдельно. */
    static List<Duration> intervalOptions(UiSettings settings, Duration selection) {
        var choices = new ArrayList<Duration>(settings.intervalOptionsMinutes().size() + 1);
        for (int minutes : settings.intervalOptionsMinutes()) {
            choices.add(Duration.ofMinutes(minutes));
        }
        if (selection != null && !choices.contains(selection)) {
            choices.add(selection);
        }
        return List.copyOf(choices);
    }
}
