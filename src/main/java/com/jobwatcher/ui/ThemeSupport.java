package com.jobwatcher.ui;

import javafx.collections.ListChangeListener;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Objects;
import java.util.function.Consumer;

final class ThemeSupport {
    private static final String STYLESHEET = Objects.requireNonNull(
            ThemeSupport.class.getResource("/css/app.css"), "JobWatcher stylesheet").toExternalForm();

    private ThemeSupport() { }

    static Runnable install(Scene scene) {
        return install(scene, ignored -> { });
    }

    static Runnable install(Scene scene, Consumer<String> log) {
        addStylesheet(scene);
        if (scene.getRoot().getStyleClass().stream().noneMatch(ThemeSupport::isThemeClass)) {
            apply(scene.getRoot(), "light");
        }
        ListChangeListener<Window> listener = change -> {
            while (change.next()) {
                for (Window window : change.getAddedSubList()) {
                    if (window instanceof PopupWindow popup && belongsTo(popup, scene.getWindow())) {
                        stylePopup(popup, themeClass(scene.getRoot()));
                    }
                }
            }
        };
        Window.getWindows().addListener(listener);
        ListChangeListener<String> titleListener = change -> { };
        if (scene.getWindow() instanceof Stage stage) {
            var title = WindowsTitleBar.bind(stage, log);
            title.accept(WindowsTitleBar.dark(themeClass(scene.getRoot()).substring("theme-".length())));
            titleListener = change -> {
                while (change.next()) {
                    for (String item : change.getAddedSubList()) {
                        if (isThemeClass(item)) title.accept(WindowsTitleBar.dark(item.substring("theme-".length())));
                    }
                }
            };
            scene.getRoot().getStyleClass().addListener(titleListener);
        }
        var detach = titleListener;
        return () -> {
            Window.getWindows().removeListener(listener);
            scene.getRoot().getStyleClass().removeListener(detach);
        };
    }

    static void apply(Parent root, String theme) {
        String themeClass = "theme-" + switch (theme) {
            case "gray" -> "gray";
            case "oled" -> "oled";
            default -> "light";
        };
        setThemeClass(root, themeClass);
        Scene scene = root.getScene();
        if (scene != null && scene.getWindow() != null) {
            for (Window window : Window.getWindows()) {
                if (window instanceof PopupWindow popup && belongsTo(popup, scene.getWindow())) {
                    stylePopup(popup, themeClass);
                }
            }
        }
    }

    private static boolean belongsTo(PopupWindow popup, Window owner) {
        if (owner == null) return false;
        Window current = popup.getOwnerWindow();
        while (current instanceof PopupWindow parent) current = parent.getOwnerWindow();
        return current == owner;
    }

    private static void stylePopup(PopupWindow popup, String themeClass) {
        Scene scene = popup.getScene();
        if (scene == null) return;
        setThemeClass(scene.getRoot(), themeClass);
        // PopupControl использует собственный CSS bridge вместо обычного родителя Node.
        if (popup instanceof javafx.scene.control.PopupControl control) {
            if (!control.getStyleClass().contains(themeClass)) {
                control.getStyleClass().removeIf(ThemeSupport::isThemeClass);
                control.getStyleClass().add(themeClass);
            }
        }
        scene.getRoot().lookupAll(".context-menu, .tooltip, .combo-box-popup, .list-view").forEach(node -> {
            if (node instanceof Parent parent) setThemeClass(parent, themeClass);
        });
        addStylesheet(scene);
    }

    private static void addStylesheet(Scene scene) {
        if (!scene.getStylesheets().contains(STYLESHEET)) scene.getStylesheets().add(STYLESHEET);
    }

    private static String themeClass(Parent root) {
        return root.getStyleClass().stream().filter(ThemeSupport::isThemeClass).findFirst().orElse("theme-light");
    }

    private static boolean isThemeClass(String name) {
        return name.equals("theme-light") || name.equals("theme-gray") || name.equals("theme-oled");
    }

    private static void setThemeClass(Parent root, String value) {
        if (root.getStyleClass().contains(value)) return;
        for (int i = 0; i < root.getStyleClass().size(); i++) {
            if (isThemeClass(root.getStyleClass().get(i))) {
                root.getStyleClass().set(i, value);
                return;
            }
        }
        root.getStyleClass().add(value);
    }
}
