package com.jobwatcher.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LocalIntervalWriterTest {
    @TempDir Path directory;

    @Test
    void createsLocalConfigWithoutTouchingMain() throws IOException {
        Path main = Files.writeString(directory.resolve("config.yml"), "interval: 12h\n");

        LocalIntervalWriter.write(main, "30m");

        assertContents("interval: 30m\n");
        assertEquals("interval: 12h\n", Files.readString(main));
        assertNoTemporaryFiles();
    }

    @ParameterizedTest
    @ValueSource(strings = {"12h", "\"12h\"", "'12h'"})
    void replacesOnlyTopLevelValuePreservingLayout(String old) throws IOException {
        String header = "\uFEFF# 🔔 Локальные настройки\r\nsection:\r\n  interval: 7m\r\n";
        String before = header + "'interval' :  " + old + "  # комментарий без перевода строки";
        Files.writeString(local(), before);

        LocalIntervalWriter.write(main(), " 5m ");

        assertContents(header + "'interval' :  " + old.replace("12h", "5m") + "  # комментарий без перевода строки");
        assertNoTemporaryFiles();
    }

    @Test
    void appendsToCommentOnlyConfigWithoutLosingBomOrCrlf() throws IOException {
        String before = "\uFEFF# заголовок\r\n# настройки";
        Files.writeString(local(), before);

        LocalIntervalWriter.write(main(), "5m");

        assertContents(before + "\r\ninterval: 5m\r\n");
    }

    @Test
    void normalizesInternalWhitespaceBeforeWritingPlainScalar() throws IOException {
        Files.writeString(local(), "interval: 12h # default\n");

        LocalIntervalWriter.write(main(), " 1h\r\n\t 30m\u2028 5s ");

        assertContents("interval: 1h 30m 5s # default\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r\n", " # комментарий\n", "  # комментарий без перевода строки", ""})
    void fillsBareEmptyIntervalPreservingSuffix(String suffix) throws IOException {
        Files.writeString(local(), "interval:" + suffix);

        LocalIntervalWriter.write(main(), "5m");

        assertContents("interval: 5m" + suffix);
    }

    @Test
    void insertsBeforeDocumentEndAndKeepsRootIndent() throws IOException {
        Files.writeString(local(), "---\n  options: {interval: 12h}\n... # конец");

        LocalIntervalWriter.write(main(), "5m");

        assertContents("---\n  options: {interval: 12h}\n  interval: 5m\n... # конец");
    }

    @Test
    void addsIntervalWithoutChangingBlockScalarAtEndOfFile() throws IOException {
        String before = "# заголовок\noptions:\n  note: |+\n    конец";
        Files.writeString(local(), before);

        LocalIntervalWriter.write(main(), "5m");

        assertContents("# заголовок\ninterval: 5m\noptions:\n  note: |+\n    конец");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{interval: 1h}",
            "interval: |-\n  1h\n",
            "interval: [1h]\n",
            "interval: 'first\n  second'\n",
            "? interval\n",
            "interval: 1h\n\"interval\": 2h\n",
            "interval: &saved 1h\n",
            "interval: 1h\n---\ninterval: 2h\n",
            "- interval: 1h\n",
            "password: [SYNTHETIC_SECRET\n"
    })
    void refusesUnsafeYamlWithoutModifyingFileOrExposingContent(String before) throws IOException {
        Files.writeString(local(), before);

        IOException error = assertThrows(IOException.class, () -> LocalIntervalWriter.write(main(), "5m"));

        assertFalse(error.getMessage().contains("SYNTHETIC_SECRET"));
        assertNull(error.getCause());
        assertContents(before);
        assertNoTemporaryFiles();
    }

    @Test
    void refusesInvalidIntervalAndNonYamlMainWithoutCreatingLocalFile() {
        IOException error = assertThrows(IOException.class,
                () -> LocalIntervalWriter.write(main(), "999999999999999999999999999m"));
        assertNull(error.getCause());
        assertThrows(IOException.class, () -> LocalIntervalWriter.write(main(), null));
        assertThrows(IOException.class, () -> LocalIntervalWriter.write(directory.resolve("config.json"), "5m"));
        assertFalse(Files.exists(local()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "'true'", "\"true\""})
    void replacesOnlyTopLevelRunOnStart(String old) throws IOException {
        String header = "\uFEFF# 🔔 Личные настройки\r\nsection:\r\n  runOnStart: true\r\ninterval: 12h\r\n";
        Files.writeString(local(), header + "'runOnStart' :  " + old + "  # комментарий");

        LocalIntervalWriter.writeRunOnStart(main(), false);

        assertContents(header + "'runOnStart' :  " + old.replace("true", "false") + "  # комментарий");
        assertNoTemporaryFiles();
    }

    @Test
    void appendsRunOnStartAsBooleanWithoutChangingCommonFile() throws IOException {
        Path main = Files.writeString(main(), "runOnStart: false\n");

        LocalIntervalWriter.writeRunOnStart(main, true);

        assertContents("runOnStart: true\n");
        assertEquals("runOnStart: false\n", Files.readString(main));
        assertNoTemporaryFiles();
    }

    @ParameterizedTest
    @ValueSource(strings = {"runOnStart: [true]\n", "runOnStart: true\n'runOnStart': false\n"})
    void refusesUnsafeRunOnStartWithoutChangingFile(String before) throws IOException {
        Files.writeString(local(), before);

        assertThrows(IOException.class, () -> LocalIntervalWriter.writeRunOnStart(main(), false));

        assertContents(before);
        assertNoTemporaryFiles();
    }

    @Test
    void rollsBackExistingOrNewLocalFileIfReloadFails() throws IOException {
        String before = "\uFEFF# настройки\r\nrunOnStart: true # запуск";
        Files.writeString(local(), before);
        assertThrows(IOException.class, () -> LocalIntervalWriter.writeRunOnStart(main(), false, () -> {
            assertContents(before.replace("true", "false"));
            throw new IOException();
        }));
        assertContents(before);

        Files.delete(local());
        assertThrows(IOException.class, () -> LocalIntervalWriter.writeRunOnStart(main(), false, () -> {
            assertContents("runOnStart: false\n");
            throw new IOException();
        }));
        assertFalse(Files.exists(local()));
        assertNoTemporaryFiles();
    }

    @Test
    void doesNotOverwriteConcurrentChangeWhenRollingBack() throws IOException {
        String concurrent = "# Изменено извне\nrunOnStart: true\n";
        assertThrows(LocalIntervalWriter.RollbackException.class,
                () -> LocalIntervalWriter.writeRunOnStart(main(), false, () -> {
                    Files.writeString(local(), concurrent);
                    throw new IOException();
                }));
        assertContents(concurrent);
        assertNoTemporaryFiles();
    }

    private Path main() {
        return directory.resolve("config.yaml");
    }

    private Path local() {
        return directory.resolve("config.local.yaml");
    }

    private void assertContents(String contents) throws IOException {
        assertArrayEquals(contents.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(local()));
    }

    private void assertNoTemporaryFiles() throws IOException {
        try (var files = Files.list(directory)) {
            assertEquals(List.of(), files.filter(path -> path.getFileName().toString().endsWith(".tmp")).toList());
        }
    }
}
