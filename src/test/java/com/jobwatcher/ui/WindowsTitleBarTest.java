package com.jobwatcher.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WindowsTitleBarTest {
    @Test void mapsThemesToNativeDarkMode() {
        assertFalse(WindowsTitleBar.dark("light"));
        assertTrue(WindowsTitleBar.dark("gray"));
        assertTrue(WindowsTitleBar.dark("oled"));
    }

    @Test void missingWindowIsSafe() {
        assertFalse(WindowsTitleBar.apply("JobWatcher test without a window", true));
    }
}
