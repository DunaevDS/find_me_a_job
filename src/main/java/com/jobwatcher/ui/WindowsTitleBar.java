package com.jobwatcher.ui;

import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import javafx.animation.PauseTransition;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.function.Consumer;

final class WindowsTitleBar {
    private WindowsTitleBar() { }

    static boolean dark(String theme) {
        return "gray".equals(theme) || "oled".equals(theme);
    }

    static Consumer<Boolean> bind(Stage stage, Consumer<String> log) {
        if (!Platform.isWindows()) return ignored -> { };
        boolean[] desired = {false};
        Boolean[] lastLogged = {null};
        var retry = new PauseTransition(Duration.millis(150));
        Runnable apply = () -> {
            if (!stage.isShowing()) return;
            boolean success = apply(stage.getTitle(), desired[0]);
            if (success && !Boolean.valueOf(desired[0]).equals(lastLogged[0])) {
                lastLogged[0] = desired[0];
                log.accept("title bar: " + (desired[0] ? "dark" : "light") + " applied");
            }
        };
        retry.setOnFinished(event -> apply.run());
        Runnable refresh = () -> { apply.run(); retry.playFromStart(); };
        stage.addEventHandler(WindowEvent.WINDOW_SHOWN, event -> refresh.run());
        stage.addEventHandler(WindowEvent.WINDOW_HIDDEN, event -> retry.stop());
        stage.focusedProperty().addListener((observable, old, focused) -> { if (focused) refresh.run(); });
        return dark -> { desired[0] = dark; if (stage.isShowing()) refresh.run(); };
    }

    static boolean apply(String title, boolean dark) {
        if (!Platform.isWindows() || title == null || title.isBlank()) return false;
        try {
            var matches = new ArrayList<HWND>(1);
            long pid = ProcessHandle.current().pid();
            User32 user = User32.INSTANCE;
            user.EnumWindows((hwnd, ignored) -> {
                if (!user.IsWindowVisible(hwnd)) return true;
                var owner = new IntByReference();
                user.GetWindowThreadProcessId(hwnd, owner);
                if (Integer.toUnsignedLong(owner.getValue()) != pid) return true;
                char[] buffer = new char[512];
                if (user.GetWindowText(hwnd, buffer, buffer.length) > 0 && title.equals(Native.toString(buffer))) matches.add(hwnd);
                return true;
            }, null);
            // Не меняем чужое окно при неоднозначном совпадении.
            if (matches.size() != 1) return false;
            var value = new IntByReference(dark ? 1 : 0);
            var hwnd = matches.getFirst();
            return Dwm.INSTANCE.DwmSetWindowAttribute(hwnd, 20, value, 4) == 0
                    || Dwm.INSTANCE.DwmSetWindowAttribute(hwnd, 19, value, 4) == 0;
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    public interface Dwm extends StdCallLibrary {
        Dwm INSTANCE = Native.load("dwmapi", Dwm.class);
        int DwmSetWindowAttribute(HWND hwnd, int attribute, IntByReference value, int size);
    }
}
