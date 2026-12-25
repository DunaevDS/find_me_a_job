package com.jobwatcher.config;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

public final class TablePreferences {
    public static final String TITLE = "title";
    public static final String UNGRADED = "none";
    public static final List<String> COLUMN_IDS = List.of("new", "source", "category", TITLE,
            "company", "salary", "city", "date", "query", "level");
    private static final Set<String> LEVELS = Set.of("junior", "middle", "senior", "lead", "intern", UNGRADED);

    private TablePreferences() { }

    public static List<String> normalizeHidden(Collection<String> ids) {
        return normalized(ids).stream().filter(COLUMN_IDS::contains).filter(id -> !TITLE.equals(id)).toList();
    }

    public static List<String> normalizeLevels(Collection<String> ids) {
        return normalized(ids).stream().filter(LEVELS::contains).toList();
    }

    public static List<String> normalizeCompanies(Collection<String> names) {
        return names == null ? List.of() : names.stream().filter(Objects::nonNull).map(String::strip).distinct().toList();
    }

    private static List<String> normalized(Collection<String> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull)
                .map(id -> id.strip().toLowerCase(Locale.ROOT)).distinct().toList();
    }
}
