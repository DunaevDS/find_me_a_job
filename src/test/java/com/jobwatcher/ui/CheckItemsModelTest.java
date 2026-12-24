package com.jobwatcher.ui;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckItemsModelTest {
    private final CheckItemsModel model = new CheckItemsModel("Нет источников");

    @Test
    void showsEmptyTextBeforeAddingAndAfterClearingItems() {
        assertEquals("Нет источников", model.summaryText());
        model.setItems(Map.of("hh", "HeadHunter"));
        assertEquals("HeadHunter", model.summaryText());
        assertTrue(model.setItems(null));
        assertFalse(model.setItems(Map.of()));
        assertTrue(model.selectedIds().isEmpty());
        assertEquals("Нет источников", model.summaryText());
    }

    @Test
    void summarizesAllNoneAndPartialSelection() {
        model.setItems(items("hh", "HeadHunter", "habr", "Хабр Карьера", "superjob", "SuperJob"));
        assertEquals("Все", model.summaryText());
        model.setSelectedIds(Set.of("superjob", "hh"));
        assertEquals("2 из 3", model.summaryText());
        model.setSelectedIds(Set.of("habr"));
        assertEquals("Хабр Карьера", model.summaryText());
        model.setSelectedIds(null);
        assertEquals("Ничего не выбрано", model.summaryText());
    }

    @Test
    void filtersUnknownIdsAndKeepsImmutableSnapshotsInItemOrder() {
        var labels = items("hh", "HeadHunter", "habr", "Хабр Карьера", "superjob", "SuperJob");
        model.setItems(labels);
        labels.clear();
        var ids = new LinkedHashSet<>(List.of("superjob", "hh", "unknown"));
        model.setSelectedIds(ids);
        ids.clear();
        var selected = model.selectedIds();
        assertEquals(List.of("hh", "superjob"), List.copyOf(selected));
        assertThrows(UnsupportedOperationException.class, () -> selected.add("habr"));
        model.setSelectedIds(Set.of());
        assertEquals(List.of("hh", "superjob"), List.copyOf(selected));
    }

    @Test
    void preservesChecksOnReloadAndSelectsNewIds() {
        model.setItems(items("hh", "HeadHunter", "habr", "Хабр Карьера", "old", "Удаляется"));
        model.setSelectedIds(Set.of("hh", "old"));
        model.setItems(items("superjob", "SuperJob", "habr", "Хабр Карьера", "hh", "hh.ru"));
        assertEquals(List.of("superjob", "hh"), List.copyOf(model.selectedIds()));
        model.setItems(items("habr", "Хабр Карьера", "superjob", "Новое имя"));
        assertEquals("Новое имя", model.summaryText());
    }

    @Test
    void recognizesReorderingAndRenamingWithoutChangingSelectedMembership() {
        model.setItems(items("hh", "HeadHunter", "habr", "Хабр Карьера"));
        assertFalse(model.setItems(items("hh", "HeadHunter", "habr", "Хабр Карьера")));
        assertTrue(model.setItems(items("habr", "Хабр Карьера", "hh", "HeadHunter")));
        assertEquals(List.of("habr", "hh"), List.copyOf(model.selectedIds()));
        assertFalse(model.setSelectedIds(Set.of("hh", "habr", "unknown")));
        assertTrue(model.setSelectedIds(Set.of("hh")));
        assertTrue(model.setItems(items("habr", "Хабр Карьера", "hh", "hh.ru")));
        assertEquals(Set.of("hh"), model.selectedIds());
        assertEquals("hh.ru", model.summaryText());
    }

    private static LinkedHashMap<String, String> items(String... pairs) {
        var labels = new LinkedHashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) {
            labels.put(pairs[i], pairs[i + 1]);
        }
        return labels;
    }
}
