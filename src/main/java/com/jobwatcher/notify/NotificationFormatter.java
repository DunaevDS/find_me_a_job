package com.jobwatcher.notify;

import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.model.Vacancy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

final class NotificationFormatter {
    private static final String HEADER = "JobWatcher: новые вакансии\n\n";
    private static final String SEPARATOR = "\n\n";

    private NotificationFormatter() { }

    static List<Batch> batches(List<StoredVacancy> items, int batchSize, Map<String, String> labels, int maxLength) {
        if (batchSize < 1 || maxLength <= HEADER.length()) {
            throw new IllegalArgumentException("Некорректный размер пакета уведомлений");
        }
        List<Batch> batches = new ArrayList<>();
        StringBuilder text = new StringBuilder(HEADER);
        int count = 0;
        for (StoredVacancy item : items) {
            String entry = format(item.vacancy(), labels, maxLength - HEADER.length());
            if (count > 0 && (count == batchSize || (long) text.length() + SEPARATOR.length() + entry.length() > maxLength)) {
                batches.add(new Batch(text.toString(), count));
                text.setLength(HEADER.length());
                count = 0;
            }
            if (count > 0) {
                text.append(SEPARATOR);
            }
            text.append(entry);
            count++;
        }
        if (count > 0) {
            batches.add(new Batch(text.toString(), count));
        }
        return batches;
    }

    private static String format(Vacancy vacancy, Map<String, String> labels, int limit) {
        String title = singleLine(vacancy.title());
        String category = vacancy.category();
        StringJoiner details = new StringJoiner(" · ");
        add(details, vacancy.company());
        add(details, vacancy.salary());
        add(details, vacancy.city());
        add(details, vacancy.source());
        add(details, category == null ? null : labels.getOrDefault(category, category));
        String url = singleLine(vacancy.url());
        String text = (title.isEmpty() ? "Без названия" : title)
                + (details.length() == 0 ? "" : "\n" + details);
        if (!url.isEmpty() && url.length() < limit - 1) {
            return truncate(text, limit - url.length() - 1) + "\n" + url;
        }
        return truncate(text, limit);
    }

    private static void add(StringJoiner details, String value) {
        String normalized = singleLine(value);
        if (!normalized.isEmpty()) {
            details.add(normalized);
        }
    }

    private static String singleLine(String value) {
        return value == null ? "" : value.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").strip();
    }

    private static String truncate(String value, int limit) {
        if (value.length() <= limit) {
            return value;
        }
        int end = limit - 1;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end) + "…";
    }

    record Batch(String text, int count) { }
}
