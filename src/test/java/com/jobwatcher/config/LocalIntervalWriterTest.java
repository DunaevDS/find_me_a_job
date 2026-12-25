package com.jobwatcher.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @ParameterizedTest
    @ValueSource(strings = {"light", "'light'", "\"light\""})
    void replacesOnlyUiThemePreservingCommentsLayoutAndOtherKeys(String old) throws IOException {
        String header = "\uFEFF# 🔔 настройки\r\nnotifications: {theme: light}\r\n"
                + "'ui': # интерфейс\r\n    intervalPresets: [1h, 2h]\r\n";
        Files.writeString(local(), header + "    'theme':  " + old + "  # комментарий");

        LocalIntervalWriter.writeTheme(main(), "oled");

        assertContents(header + "    'theme':  " + old.replace("light", "oled") + "  # комментарий");
        assertNoTemporaryFiles();
    }

    @Test
    void createsLocalUiSectionWithoutTouchingSharedConfig() throws IOException {
        Files.writeString(main(), "ui: {theme: light, windowWidth: 900}\n");

        var loaded = LocalIntervalWriter.writeTheme(main(), "gray", () -> ConfigLoader.load(main()));

        assertContents("ui:\n  theme: gray\n");
        assertEquals("ui: {theme: light, windowWidth: 900}\n", Files.readString(main()));
        assertEquals("gray", loaded.ui().theme());
        assertEquals(900, loaded.ui().windowWidth());
    }

    @Test
    void insertsThemeInExistingBlockAndFlowUiWithoutChangingNeighborValues() throws IOException {
        for (String before : List.of("ui:\n    windowWidth: 900 # ширина\n", "ui: {windowWidth: 900} # окно\n",
                "{ui: {windowWidth: 900}} # корневой объект\n", "ui: # пустой раздел\n")) {
            Files.writeString(main(), "ui: {windowWidth: 900}\n");
            Files.writeString(local(), before);

            var loaded = LocalIntervalWriter.writeTheme(main(), "gray", () -> ConfigLoader.load(main()));

            assertEquals("gray", loaded.ui().theme());
            assertEquals(900, loaded.ui().windowWidth());
            assertArrayEquals(before.getBytes(StandardCharsets.UTF_8), Files.readString(local())
                    .replace("    theme: gray\n", "").replace("theme: gray, ", "")
                    .replace("  theme: gray\n", "").getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void rollsBackThemeOnReloadFailureAndRejectsLegacyJson() throws IOException {
        String before = "ui: {windowWidth: 900, theme: light} # интерфейс\n";
        Files.writeString(local(), before);

        assertThrows(IOException.class, () -> LocalIntervalWriter.writeTheme(main(), "oled", () -> {
            assertContents(before.replace("light", "oled"));
            throw new IOException();
        }));
        assertThrows(IOException.class, () -> LocalIntervalWriter.writeTheme(main(), "invalid"));
        assertThrows(IOException.class, () -> LocalIntervalWriter.writeTheme(directory.resolve("config.json"), "oled"));
        assertContents(before);
        assertNoTemporaryFiles();
    }

    @Test
    void writesTablePreferencesTogetherWithThemeAndOverridesSharedDefaults() throws IOException {
        String shared = "ui: {hiddenColumns: [source], levelFilter: [senior], windowWidth: 950}\n";
        Files.writeString(main(), shared);

        LocalIntervalWriter.writeHiddenColumns(main(), List.of("title", "salary", "unknown", " SALARY "));
        LocalIntervalWriter.writeTheme(main(), "oled");
        LocalIntervalWriter.writeLevelFilter(main(), List.of("unknown"));

        assertContents("ui:\n  levelFilter: []\n  theme: oled\n  hiddenColumns: [salary]\n");
        var ui = ConfigLoader.load(main()).ui();
        assertEquals(List.of("salary"), ui.hiddenColumns());
        assertEquals(List.of(), ui.levelFilter());
        assertEquals("oled", ui.theme());
        assertEquals(950, ui.windowWidth());
        assertEquals(shared, Files.readString(main()));
        assertNoTemporaryFiles();
    }

    @Test
    void editsBlockListKeepingBomCrlfAndCommentsWhenGrowingAndClearing() throws IOException {
        String header = "\uFEFF# 🔔 настройки\r\nui:\r\n  hiddenColumns: # колонки\r\n";
        String footer = "  windowWidth: 970 # ширина";
        Files.writeString(main(), "ui: {hiddenColumns: [source]}\n");
        Files.writeString(local(), header + "    - 'company' # компания\r\n" + footer);

        LocalIntervalWriter.writeHiddenColumns(main(), List.of("salary", "city"));
        assertContents(header + "    - 'salary' # компания\r\n    - city\r\n" + footer);
        assertEquals(List.of("salary", "city"), ConfigLoader.load(main()).ui().hiddenColumns());

        LocalIntervalWriter.writeHiddenColumns(main(), List.of("title"));
        assertContents(header.replace("hiddenColumns:", "hiddenColumns: []") + "     # компания\r\n" + footer);
        assertEquals(List.of(), ConfigLoader.load(main()).ui().hiddenColumns());
        assertNoTemporaryFiles();
    }

    @Test
    void editsFlowListKeepingCommentsAndNeighborEntries() throws IOException {
        Files.writeString(main(), "{}\n");
        String before = "{ui: {levelFilter: [ # уровни\n  'junior', # первый,\n  senior, # второй\n  ], theme: gray}} # конец\n";
        Files.writeString(local(), before);

        LocalIntervalWriter.writeLevelFilter(main(), List.of("middle"));
        assertContents(before.replace("'junior',", "'middle'").replace("senior,", ""));
        assertEquals(List.of("middle"), ConfigLoader.load(main()).ui().levelFilter());

        LocalIntervalWriter.writeLevelFilter(main(), List.of("lead", "intern"));
        assertContents(before.replace("'junior',", "'lead', intern").replace("senior,", ""));
        assertEquals(List.of("lead", "intern"), ConfigLoader.load(main()).ui().levelFilter());
        assertNoTemporaryFiles();
    }

    @Test
    void preservesCommentImmediatelyAfterRemovedFlowComma() throws IOException {
        Files.writeString(main(), "{}\n");
        Files.writeString(local(), "ui: {levelFilter: [junior,# без пробела\n  senior]}\n");

        LocalIntervalWriter.writeLevelFilter(main(), List.of("lead"));

        assertContents("ui: {levelFilter: [lead # без пробела\n  ]}\n");
        assertEquals(List.of("lead"), ConfigLoader.load(main()).ui().levelFilter());
    }

    @Test
    void createsLocalCompanyFilterAndKeepsItWhenWritingOtherPreferences() throws IOException {
        Files.writeString(main(), "{}\n");

        LocalIntervalWriter.writeCompanyFilter(main(), List.of("  O'Reilly  "));
        LocalIntervalWriter.writeTheme(main(), "oled");

        assertContents("ui:\n  theme: oled\n  companyFilter: [\"O'Reilly\"]\n");
        assertEquals(List.of("O'Reilly"), ConfigLoader.load(main()).ui().companyFilter());
        assertNoTemporaryFiles();
    }

    @Test
    void writesCompanyFilterInFlowYamlWithoutInterpretingNames() throws IOException {
        String shared = "ui: {companyFilter: [Shared], windowWidth: 970}\n";
        Files.writeString(main(), shared);
        String before = "{ui: {companyFilter: [Old, # компания\n  'Other'], theme: gray}, storage: {dataDir: data}} # конец\n";
        Files.writeString(local(), before);
        var values = List.of("", "A, B: \"R&D\" # [X] / \\", "Line\nBreak", "Next\u0085Line\u2028Here",
                "null", "false", "${HOME}", "Компания 🚀");

        LocalIntervalWriter.writeCompanyFilter(main(), values);

        var ui = ConfigLoader.load(main(), name -> "not the company").ui();
        assertEquals(values, ui.companyFilter());
        assertEquals("gray", ui.theme());
        assertEquals(970, ui.windowWidth());
        assertTrue(Files.readString(local()).contains("companyFilter: [\"\", # компания\n"));
        assertTrue(Files.readString(local()).endsWith("], theme: gray}, storage: {dataDir: data}} # конец\n"));
        assertEquals(shared, Files.readString(main()));
        assertNoTemporaryFiles();
    }

    @Test
    void writesAndClearsCompanyFilterInBlockYamlKeepingCommentsAndNestedKeys() throws IOException {
        Files.writeString(main(), "ui: {companyFilter: [Shared]}\n");
        String header = "\uFEFF# 🔔 настройки\r\nui:\r\n  companyFilter: # компании\r\n";
        String footer = "  theme: gray # тема\r\nemailProviders: {ui: {companyFilter: [Nested]}}\r\n";
        Files.writeString(local(), header + "    - 'Old' # первая\r\n" + footer);

        LocalIntervalWriter.writeCompanyFilter(main(), Arrays.asList("  A: # B ", "A: # B", null, " "));
        String expected = header + "    - \"A: # B\" # первая\r\n    - \"\"\r\n" + footer;
        assertContents(expected);
        assertEquals(List.of("A: # B", ""), ConfigLoader.load(main()).ui().companyFilter());

        LocalIntervalWriter.writeCompanyFilter(main(), List.of());
        String cleared = header.replace("companyFilter:", "companyFilter: []") + "     # первая\r\n" + footer;
        assertContents(cleared);
        assertEquals(List.of(), ConfigLoader.load(main()).ui().companyFilter());
        assertNoTemporaryFiles();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ui: {levelFilter: [[junior]], theme: gray}\n",
            "ui: {levelFilter: [junior], 'levelFilter': [senior]}\n",
            "ui: {levelFilter: &saved [junior]}\n",
            "ui:\n  levelFilter: # SYNTHETIC_SECRET\n    - |-\n      junior\n"
    })
    void rejectsUnsafeTablePreferencesWithoutChangingFile(String before) throws IOException {
        Files.writeString(local(), before);

        var error = assertThrows(IOException.class, () -> LocalIntervalWriter.writeLevelFilter(main(), List.of("senior")));
        assertFalse(error.getMessage().contains("SYNTHETIC_SECRET"));
        assertNull(error.getCause());
        assertThrows(IOException.class, () -> LocalIntervalWriter.writeHiddenColumns(local(), List.of("company")));
        assertThrows(IOException.class,
                () -> LocalIntervalWriter.writeHiddenColumns(directory.resolve("config.json"), List.of("company")));
        assertContents(before);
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
