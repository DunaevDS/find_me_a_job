package com.jobwatcher.ui;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.core.PollScheduler;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.function.Consumer;

public final class JobWatcherApp extends Application {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    private static volatile Consumer<String> console;
    private MainView view;
    private PollScheduler scheduler;
    private Runnable removeThemeListener = () -> { };

    public static void launchWindow(Path configPath, Consumer<String> consoleLog) {
        console = Objects.requireNonNull(consoleLog);
        try {
            Application.launch(JobWatcherApp.class, configPath.toString());
        } finally {
            console = null;
        }
    }

    @Override
    public void start(Stage stage) {
        Path configPath = Path.of(getParameters().getRaw().getFirst());
        var defaults = AppConfig.UiSettings.defaults();
        view = new MainView(configPath, getHostServices()::showDocument);
        stage.setTitle("JobWatcher — поиск вакансий");
        var scene = new Scene(view.root());
        stage.setScene(scene);
        Consumer<String> consoleLog = console;
        removeThemeListener = ThemeSupport.install(scene, message -> {
            consoleLog.accept(message);
            view.appendLog(LocalDateTime.now().format(TIMESTAMP) + " " + message);
        });
        stage.setWidth(defaults.windowWidth());
        stage.setHeight(defaults.windowHeight());
        view.bindWindow(stage);
        scheduler = new PollScheduler(configPath, view::update, message -> {
            var line = LocalDateTime.now().format(TIMESTAMP) + " " + message;
            consoleLog.accept(message);
            view.appendLog(line);
        });
        view.bind(scheduler);
        stage.setOnHidden(event -> Platform.exit());
        stage.show();
        stage.centerOnScreen();
        scheduler.start();
    }

    @Override
    public void stop() {
        removeThemeListener.run();
        if (scheduler != null) scheduler.close();
        if (view != null) view.close();
    }
}
