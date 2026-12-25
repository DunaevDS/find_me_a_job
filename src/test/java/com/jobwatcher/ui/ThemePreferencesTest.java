package com.jobwatcher.ui;

import com.jobwatcher.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ThemePreferencesTest {
    @TempDir Path temp;

    @Test void latestThemeWinsAndClosingFlushesChangesWithoutScheduler() throws Exception {
        var config = temp.resolve("config.yaml");
        Files.writeString(config, "ui: {theme: light}\n");
        var local = temp.resolve("config.local.yaml");
        Files.writeString(local, "# Keep this comment\nrunOnStart: false\n");
        var prefs = new ThemePreferences(config, line -> { });
        try (prefs) {
            for (int i = 0; i < 50; i++) {
                prefs.save("gray");
                prefs.save("light");
            }
            prefs.save("oled");
        }
        assertTrue(prefs.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals("oled", ConfigLoader.load(config).ui().theme());
        assertTrue(Files.readString(local).startsWith("# Keep this comment\nrunOnStart: false\n"));
    }

    @Test void legacyJsonNeverCreatesLocalYaml() throws Exception {
        var prefs = new ThemePreferences(temp.resolve("config.json"), line -> { });
        try (prefs) { prefs.save("gray"); }
        assertTrue(prefs.awaitTermination(5, TimeUnit.SECONDS));
        assertFalse(Files.exists(temp.resolve("config.local.yaml")));
    }
}
