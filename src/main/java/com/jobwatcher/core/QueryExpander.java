package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class QueryExpander {
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private QueryExpander() { }

    public static List<String> expand(List<AppConfig.Query> queries, List<String> words) {
        var levelWords = words.stream().map(QueryExpander::normalize).filter(s -> !s.isEmpty())
                .map(Pattern::quote).distinct().toList();
        Pattern levels = levelWords.isEmpty() ? null : Pattern.compile(
                "(?<![\\p{L}\\p{N}_])(?:" + String.join("|", levelWords) + ")(?![\\p{L}\\p{N}_])");
        var originals = new LinkedHashSet<String>();
        var broad = new ArrayList<String>();
        for (AppConfig.Query query : queries) {
            String text = normalize(query.text());
            if (text.isEmpty()) continue;
            String expanded = query.expandLevels() && levels != null ? normalize(levels.matcher(text).replaceAll(" ")) : text;
            if (expanded.equals(text)) originals.add(text);
            else {
                originals.add(text);
                if (!expanded.isEmpty()) broad.add(expanded);
            }
        }
        // Узкий запрос имеет приоритет, даже если его широкий вариант задан в конфиге раньше.
        var result = new LinkedHashSet<String>();
        var broadSet = new LinkedHashSet<>(broad);
        originals.stream().filter(s -> !broadSet.contains(s)).forEach(result::add);
        originals.stream().filter(broadSet::contains).forEach(result::add);
        result.addAll(broad);
        return List.copyOf(result);
    }

    static String normalize(String value) {
        return value == null ? "" : SPACE.matcher(value.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }
}
