package com.jobwatcher.notify;

import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NotificationFormatterTest {
    @Test
    void respectsBatchSizeAndInputOrder() {
        var batches = NotificationFormatter.batches(List.of(item("Первый"), item("Второй"), item("Третий")),
                2, Map.of("java", "Java-разработка"), 4096);

        assertEquals(List.of(2, 1), batches.stream().map(NotificationFormatter.Batch::count).toList());
        String text = batches.getFirst().text();
        assertTrue(text.indexOf("Первый") < text.indexOf("Второй"));
        assertTrue(text.contains("Компания · 100 000 · Москва · hh · Java-разработка"));
        assertTrue(batches.getLast().text().contains("Третий"));
    }

    @Test
    void splitsByLengthWithoutDroppingVacanciesOrBreakingUnicodeOrLinks() {
        var batches = NotificationFormatter.batches(List.of(item("🙂".repeat(4096)), item("Последний")),
                10, Map.of(), 4096);

        assertEquals(List.of(1, 1), batches.stream().map(NotificationFormatter.Batch::count).toList());
        String text = batches.getFirst().text();
        assertTrue(text.length() <= 4096);
        assertFalse(text.codePoints().anyMatch(code -> code >= 0xD800 && code <= 0xDFFF));
        assertTrue(text.endsWith("…\nhttps://example.test/1"));
        assertTrue(batches.getLast().text().contains("Последний"));
    }

    static StoredVacancy item(String title) {
        var vacancy = new Vacancy("hh", "1", title, "Компания", "100 000", "Москва", null,
                "https://example.test/1", null, null, null, "java");
        return new StoredVacancy(vacancy, Instant.EPOCH, Instant.EPOCH, true);
    }
}
