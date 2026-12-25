package com.jobwatcher;

import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.core.PollEngine;
import com.jobwatcher.ui.JobWatcherApp;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

public final class Main {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");

    private Main() { }

    public static void main(String[] args) {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        Options options;
        Path config;
        try {
            options = Options.parse(args);
            if (options.help()) {
                System.out.println("JobWatcher: java [-Djobwatcher.config=путь] -jar job-watcher-1.0.0.jar [--once] [--config путь] [--help]");
                System.out.println("Настройки: config.yaml и необязательный config.local.yaml рядом с ним; legacy .json читается без личного файла.");
                return;
            }
            config = ConfigLoader.resolve(options.config());
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage() + " (см. --help)");
            System.exit(1);
            return;
        }
        if (options.once()) {
            int code = runOnce(config);
            if (code != 0) System.exit(code);
        } else {
            try {
                JobWatcherApp.launchWindow(config, consoleLogger(line -> { }));
            } catch (RuntimeException | LinkageError ex) {
                System.err.println("Не удалось запустить JavaFX. Для работы без окна используйте --once.");
                ex.printStackTrace(System.err);
                System.exit(1);
            }
        }
    }

    private static int runOnce(Path path) {
        System.out.println("Конфиг: " + path);
        try (var engine = new PollEngine(consoleLogger(line -> { }))) {
            var config = ConfigLoader.load(path);
            var result = engine.poll(config);
            System.out.println("Уникальных по источникам: " + result.sourceTotals() + ". Данные: " + config.dataDir());
            result.found().forEach(v -> System.out.printf("%s | %s | %s | %s | %s | %s | %s | %s%n",
                    v.source(), v.title(), v.company(), v.city(), v.salary(), v.url(), v.query(), v.category()));
            return 0;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            System.err.println("Опрос прерван");
            return 1;
        } catch (Exception ex) {
            System.err.println("Ошибка: " + ex);
            return 1;
        }
    }

    private static Consumer<String> consoleLogger(Consumer<String> listener) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) {
                String line = LocalDateTime.now().format(TIMESTAMP) + " " + record.getMessage();
                System.out.println(line);
                listener.accept(line);
            }
            @Override public void flush() { System.out.flush(); }
            @Override public void close() { flush(); }
        });
        return message -> logger.log(Level.INFO, message);
    }

    private record Options(boolean once, boolean help, Path config) {
        static Options parse(String[] args) {
            boolean once = false;
            boolean help = false;
            Path config = null;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--once" -> once = true;
                    case "--help", "-h" -> help = true;
                    case "--config" -> {
                        if (++i == args.length || args[i].isBlank() || args[i].startsWith("--")) {
                            throw new IllegalArgumentException("После --config нужен путь");
                        }
                        config = Path.of(args[i]);
                    }
                    default -> throw new IllegalArgumentException("Неизвестный аргумент: " + args[i]);
                }
            }
            return new Options(once, help, config);
        }
    }
}
