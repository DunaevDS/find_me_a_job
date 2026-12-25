package com.jobwatcher.ui;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.control.cell.CheckBoxListCell;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

final class CompanyFilterDialog {
    private CompanyFilterDialog() { }

    static void show(Window owner, String theme, List<String> available, Set<String> initial,
                     Consumer<Set<String>> onApply) {
        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle("Фильтр по компаниям");
        stage.setMinWidth(475);
        stage.setMinHeight(335);

        List<Choice> choices = new ArrayList<>();
        for (String name : available) choices.add(new Choice(name, true, initial.contains(name)));
        Set<String> known = Set.copyOf(available);
        initial.stream().filter(name -> !known.contains(name)).sorted()
                .forEach(name -> choices.add(new Choice(name, false, true)));
        var visible = new FilteredList<>(FXCollections.observableArrayList(choices));

        TextField search = new TextField();
        search.setPromptText("Поиск по названию");
        search.setAccessibleText("Поиск по названию компании");
        search.textProperty().addListener((observable, old, text) -> {
            String query = text.strip().toLowerCase(Locale.ROOT);
            visible.setPredicate(choice -> choice.nameLabel().toLowerCase(Locale.ROOT).contains(query));
        });

        ListView<Choice> list = new ListView<>(visible);
        list.setAccessibleText("Компании из истории вакансий");
        list.setPlaceholder(new Label(choices.isEmpty() ? "В истории пока нет компаний" : "Компании не найдены"));
        list.setCellFactory(CheckBoxListCell.forListView(Choice::selected, new StringConverter<Choice>() {
            @Override public String toString(Choice choice) {
                return choice.available() ? choice.nameLabel() : choice.nameLabel() + " (нет в истории)";
            }

            @Override public Choice fromString(String value) { throw new UnsupportedOperationException(); }
        }));
        list.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() != KeyCode.SPACE || !list.isFocused()) return;
            Choice choice = list.getFocusModel().getFocusedItem();
            if (choice != null) {
                choice.selected().set(!choice.selected().get());
                event.consume();
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        Button selectAll = new Button("Выбрать все");
        selectAll.setOnAction(event -> selectVisible(visible, true));
        Button selectNone = new Button("Снять все");
        selectNone.setOnAction(event -> selectVisible(visible, false));
        Button reset = new Button("Сбросить фильтр");
        reset.setOnAction(event -> {
            choices.forEach(choice -> choice.selected().set(false));
            search.clear();
        });
        HBox bulk = new HBox(8, selectAll, selectNone, reset);

        Button ok = new Button("OK");
        ok.setDefaultButton(true);
        ok.getStyleClass().add("primary-action");
        ok.setOnAction(event -> {
            Set<String> selected = new LinkedHashSet<>();
            choices.stream().filter(choice -> choice.selected().get()).forEach(choice -> selected.add(choice.name()));
            stage.hide();
            if (!initial.equals(selected)) onApply.accept(selected);
        });
        Button cancel = new Button("Отмена");
        cancel.setCancelButton(true);
        cancel.setOnAction(event -> stage.hide());
        HBox actions = new HBox(8, ok, cancel);
        actions.setAlignment(Pos.CENTER_RIGHT);

        Label hint = new Label("Первые две кнопки меняют только найденные компании из истории. "
                + "Если ничего не выбрано, фильтр не применяется.");
        hint.setWrapText(true);
        VBox content = new VBox(8, search, list, bulk, hint, actions);
        content.getStyleClass().add("app-shell");
        content.setPadding(new Insets(12));
        Scene scene = new Scene(content, 520, 460);
        stage.setScene(scene);
        ThemeSupport.apply(content, theme);
        Runnable detachTheme = ThemeSupport.install(scene);
        stage.setOnHidden(event -> detachTheme.run());
        stage.setOnShown(event -> search.requestFocus());
        stage.show();
    }

    private static void selectVisible(List<Choice> visible, boolean selected) {
        visible.stream().filter(Choice::available).forEach(choice -> choice.selected().set(selected));
    }

    private record Choice(String name, boolean available, BooleanProperty selected) {
        private Choice(String name, boolean available, boolean selected) {
            this(name, available, new SimpleBooleanProperty(selected));
        }

        private String nameLabel() {
            return name.isEmpty() ? "Без компании" : name;
        }
    }
}
