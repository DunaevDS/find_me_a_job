package com.jobwatcher.ui;

import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.layout.HBox;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Выпадающий список независимых флажков. Используется только на JavaFX Application Thread. */
public final class CheckMenuButton extends MenuButton {
    private final CheckItemsModel model;
    private final Map<String, CheckBox> boxes = new LinkedHashMap<>();
    private final List<Runnable> listeners = new ArrayList<>();

    public CheckMenuButton(String emptyText) {
        model = new CheckItemsModel(emptyText);
        setText(model.summaryText());
    }

    public void setItems(Map<String, String> items) {
        Set<String> previous = model.selectedIds();
        if (model.setItems(items)) {
            rebuildMenu();
            syncSelection(!previous.equals(model.selectedIds()));
        }
    }

    public void setSelectedIds(Set<String> ids) {
        syncSelection(model.setSelectedIds(ids));
    }

    public Set<String> getSelectedIds() {
        return model.selectedIds();
    }

    public void addChangeListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    private void rebuildMenu() {
        boxes.clear();
        if (model.items().isEmpty()) {
            hide();
            getItems().clear();
            return;
        }

        var all = new Button("Все");
        all.setOnAction(event -> setSelectedIds(model.items().keySet()));
        var none = new Button("Снять все");
        none.setOnAction(event -> setSelectedIds(Set.of()));

        var menu = new ArrayList<MenuItem>();
        menu.add(new CustomMenuItem(new HBox(4, all, none), false));
        menu.add(new SeparatorMenuItem());
        model.items().forEach((id, label) -> {
            var box = new CheckBox(label);
            box.setOnAction(event -> {
                var ids = new LinkedHashSet<>(model.selectedIds());
                if (box.isSelected()) {
                    ids.add(id);
                } else {
                    ids.remove(id);
                }
                setSelectedIds(ids);
            });
            boxes.put(id, box);
            menu.add(new CustomMenuItem(box, false));
        });
        getItems().setAll(menu);
    }

    private void syncSelection(boolean changed) {
        boxes.forEach((id, box) -> box.setSelected(model.selectedIds().contains(id)));
        setText(model.summaryText());
        if (changed) {
            List.copyOf(listeners).forEach(Runnable::run);
        }
    }
}

final class CheckItemsModel {
    private final String emptyText;
    private Map<String, String> items = Map.of();
    private Set<String> selectedIds = Set.of();

    CheckItemsModel(String emptyText) {
        this.emptyText = Objects.requireNonNull(emptyText);
    }

    /** Сохраняет выбор оставшихся элементов. Новые элементы отмечаются. */
    boolean setItems(Map<String, String> labels) {
        var next = new LinkedHashMap<String, String>();
        if (labels != null) {
            labels.forEach((id, label) -> next.put(Objects.requireNonNull(id), Objects.requireNonNull(label)));
        }
        if (items.equals(next) && List.copyOf(items.keySet()).equals(List.copyOf(next.keySet()))) {
            return false;
        }
        var selection = new LinkedHashSet<String>();
        for (String id : next.keySet()) {
            if (!items.containsKey(id) || selectedIds.contains(id)) {
                selection.add(id);
            }
        }
        items = Collections.unmodifiableMap(next);
        selectedIds = Collections.unmodifiableSet(selection);
        return true;
    }

    boolean setSelectedIds(Set<String> ids) {
        var selection = new LinkedHashSet<String>();
        if (ids != null) {
            items.keySet().stream().filter(ids::contains).forEach(selection::add);
        }
        if (selection.equals(selectedIds)) {
            return false;
        }
        selectedIds = Collections.unmodifiableSet(selection);
        return true;
    }

    Map<String, String> items() {
        return items;
    }

    Set<String> selectedIds() {
        return selectedIds;
    }

    String summaryText() {
        if (items.isEmpty()) return emptyText;
        if (selectedIds.isEmpty()) return "Ничего не выбрано";
        if (selectedIds.size() == 1) return items.get(selectedIds.iterator().next());
        if (selectedIds.size() == items.size()) return "Все";
        return selectedIds.size() + " из " + items.size();
    }
}
