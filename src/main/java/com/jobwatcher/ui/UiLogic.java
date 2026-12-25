package com.jobwatcher.ui;

import com.jobwatcher.config.AppConfig.UiSettings;
import com.jobwatcher.model.StoredVacancy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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
        String category = row.vacancy().category();
        String source = row.vacancy().source();
        return (!onlyNew || row.isNew())
                && category != null && categoryIds.contains(category)
                && source != null && sourceIds.contains(source);
    }

    static List<String> selectedNewKeys(Collection<StoredVacancy> rows) {
        return rows.stream().filter(StoredVacancy::isNew).map(row -> row.vacancy().key()).toList();
    }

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
