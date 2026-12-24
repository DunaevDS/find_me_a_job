package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;

import java.util.List;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class VacancyFilter {
    private VacancyFilter() { }

    public static boolean matches(Vacancy vacancy, AppConfig.Filters filters) {
        return matches(vacancy, filters.includeKeywords(), filters.excludeKeywords(), filters.excludeCompanies());
    }

    public static boolean matches(Vacancy vacancy, AppConfig.Category category, List<String> excludeCompanies) {
        return matches(vacancy, category.includeKeywords(), category.excludeKeywords(), excludeCompanies);
    }

    private static boolean matches(Vacancy vacancy, List<String> includes, List<String> excludes, List<String> excludeCompanies) {
        String title = QueryExpander.normalize(vacancy.title());
        String company = QueryExpander.normalize(vacancy.company());
        List<String> include = includes.stream().map(QueryExpander::normalize)
                .filter(word -> !word.isEmpty()).toList();
        return (include.isEmpty() || include.stream().anyMatch(word -> word.contains("*")
                    ? containsWildcard(title, word) : containsToken(title, word)))
                && !containsAny(title, excludes)
                && !containsAny(company, excludeCompanies);
    }

    private static boolean containsWildcard(String title, String word) {
        String literalParts = Arrays.stream(word.split("\\*+", -1)).map(Pattern::quote)
                .collect(Collectors.joining(".*"));
        String left = word.startsWith("*") ? "" : "(?<![\\p{L}\\p{Nd}_])";
        String right = word.endsWith("*") ? "" : "(?![\\p{L}\\p{Nd}_])";
        return Pattern.compile(left + literalParts + right).matcher(title).find();
    }

    private static boolean containsToken(String title, String word) {
        for (int start = title.indexOf(word); start >= 0; start = title.indexOf(word, start + 1)) {
            int end = start + word.length();
            if ((start == 0 || !isTokenChar(title.codePointBefore(start)))
                    && (end == title.length() || !isTokenChar(title.codePointAt(end)))) return true;
        }
        return false;
    }

    private static boolean isTokenChar(int codePoint) {
        return codePoint == '_' || Character.isLetterOrDigit(codePoint);
    }

    private static boolean containsAny(String text, List<String> words) {
        return words.stream().map(QueryExpander::normalize).filter(word -> !word.isEmpty()).anyMatch(text::contains);
    }
}
