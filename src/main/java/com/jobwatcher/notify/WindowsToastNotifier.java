package com.jobwatcher.notify;

import com.jobwatcher.config.AppConfig.NotificationSettings;
import com.jobwatcher.model.Vacancy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class WindowsToastNotifier implements AutoCloseable {
    private static final NotificationSettings LEGACY_SETTINGS = new NotificationSettings(true, 8, 3, 200);
    private static final int CLOSE_TIMEOUT_SECONDS = 10;
    private static final String SCRIPT = """
            $ErrorActionPreference = 'Stop'
            $message = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('%s'))
            $null = [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime]
            $null = [Windows.UI.Notifications.ToastNotification, Windows.UI.Notifications, ContentType = WindowsRuntime]
            $null = [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime]
            $xml = New-Object Windows.Data.Xml.Dom.XmlDocument
            $xml.LoadXml('<toast><visual><binding template="ToastGeneric"><text>JobWatcher: %d новых вакансий</text><text/></binding></visual></toast>')
            $body = $xml.SelectSingleNode('/toast/visual/binding/text[2]')
            $null = $body.AppendChild($xml.CreateTextNode($message))
            $toast = [Windows.UI.Notifications.ToastNotification]::new($xml)
            $appId = '{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\\WindowsPowerShell\\v1.0\\powershell.exe'
            [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier($appId).Show($toast)
            """;

    private final Consumer<String> log;
    private final boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> {
                Thread thread = new Thread(task, "job-watcher-toast");
                thread.setDaemon(true);
                return thread;
            });

    public WindowsToastNotifier(Consumer<String> log) {
        this.log = Objects.requireNonNull(log, "log");
    }

    public void notifyNew(List<Vacancy> vacancies) {
        notifyNew(vacancies, LEGACY_SETTINGS);
    }

    public void notifyNew(List<Vacancy> vacancies, NotificationSettings settings) {
        if (!settings.windowsToast() || vacancies.isEmpty()) {
            return;
        }
        String text = message(vacancies, settings);
        if (!windows) {
            log.accept("Windows-уведомление недоступно: " + text);
            return;
        }
        try {
            int count = vacancies.size();
            executor.execute(() -> show(text, count, settings.toastTimeoutSeconds()));
        } catch (RejectedExecutionException e) {
            log.accept("Windows-уведомление не поставлено в очередь: " + text);
        }
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                executor.shutdownNow();
                log.accept("Не все Windows-уведомления завершились до таймаута");
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public static List<String> command(Path script) {
        return List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.toString());
    }

    public static String message(List<Vacancy> vacancies) {
        return message(vacancies, LEGACY_SETTINGS);
    }

    static String message(List<Vacancy> vacancies, NotificationSettings settings) {
        String text = vacancies.stream().limit(settings.maxToastTitles())
                .map(Vacancy::title)
                .map(title -> title == null || title.isBlank() ? "Без названия" : title)
                .collect(Collectors.joining("; "));
        int maxLength = settings.toastMaxLength();
        if (text.length() <= maxLength) {
            return text;
        }
        int end = maxLength - 1;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    private void show(String text, int count, int timeoutSeconds) {
        Path script = null;
        Process process = null;
        try {
            script = Files.createTempFile("job-watcher-toast-", ".ps1");
            // Base64 безопасна для литерала PowerShell; содержимое добавляется в XML текстовым узлом.
            String xmlText = text.replaceAll("[^\\x{9}\\x{A}\\x{D}\\x{20}-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}]", "\uFFFD");
            String encoded = Base64.getEncoder().encodeToString(xmlText.getBytes(StandardCharsets.UTF_8));
            Files.writeString(script, "\uFEFF" + String.format(Locale.ROOT, SCRIPT, encoded, count), StandardCharsets.UTF_8);
            var args = new ArrayList<>(command(script.toAbsolutePath()));
            args.set(0, Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell",
                    "v1.0", "powershell.exe").toString());
            ProcessBuilder builder = new ProcessBuilder(args)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            process.getOutputStream().close();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(1, TimeUnit.SECONDS);
                log.accept("Таймаут Windows-уведомления: " + text);
            } else if (process.exitValue() != 0) {
                log.accept("Windows-уведомление не показано (код " + process.exitValue() + "): " + text);
            }
        } catch (IOException | RuntimeException e) {
            log.accept("Ошибка Windows-уведомления: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (script != null) {
                try {
                    Files.deleteIfExists(script);
                } catch (IOException e) {
                    log.accept("Не удалось удалить временный скрипт уведомления: " + e.getMessage());
                }
            }
        }
    }
}
