package com.jobwatcher.notify;

import com.jobwatcher.config.AppConfig.NotificationSettings;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowsToastNotifierTest {
    private static final String NO_TITLE = "\u0411\u0435\u0437 \u043d\u0430\u0437\u0432\u0430\u043d\u0438\u044f";
    private static final String ELLIPSIS = "\u2026";

    private static Vacancy vacancy(String title) {
        return new Vacancy("hh", "1", title, "Acme", "", "", null,
                "https://example.test/1", "q", "-", "");
    }

    @Test
    void commandBuildsPowerShellInvocationWithScriptPath() {
        Path script = Path.of("C:/Program Files/Job Watcher/toast script.ps1");

        List<String> command = WindowsToastNotifier.command(script);

        assertEquals(List.of(
                "powershell.exe",
                "-NoProfile",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                script.toString()), command);
    }

    @Test
    void messageReturnsEmptyStringForNoVacancies() {
        assertEquals("", WindowsToastNotifier.message(List.of()));
    }

    @Test
    void messageUsesFirstThreeTitlesJoinedBySemicolon() {
        String message = WindowsToastNotifier.message(List.of(
                vacancy("One"), vacancy("Two"), vacancy("Three"), vacancy("Four")));

        assertEquals("One; Two; Three", message);
    }

    @Test
    void messageUsesConfiguredTitleAndLengthLimits() {
        List<Vacancy> vacancies = List.of(vacancy("One"), vacancy("Two"), vacancy("Three"));

        assertEquals("One; Two", WindowsToastNotifier.message(vacancies,
                new NotificationSettings(true, 5, 2, 8)));
        assertEquals("One; T" + ELLIPSIS, WindowsToastNotifier.message(vacancies,
                new NotificationSettings(true, 5, 2, 7)));
        assertEquals(ELLIPSIS, WindowsToastNotifier.message(vacancies,
                new NotificationSettings(true, 5, 2, 1)));
    }

    @Test
    void disabledSettingsSkipNotificationEvenAfterClose() {
        List<String> logs = new ArrayList<>();
        WindowsToastNotifier notifier = new WindowsToastNotifier(logs::add);
        notifier.close();

        notifier.notifyNew(List.of(vacancy("One")), new NotificationSettings(false, 5, 2, 8));

        assertTrue(logs.isEmpty());
    }

    @Test
    void messageReplacesNullOrBlankTitles() {
        String message = WindowsToastNotifier.message(List.of(
                vacancy(null), vacancy("   "), vacancy("Real")));

        assertEquals(NO_TITLE + "; " + NO_TITLE + "; Real", message);
    }

    @Test
    void messageKeepsTitleOfExactlyMaxLengthWithoutEllipsis() {
        String title = "a".repeat(200);

        String message = WindowsToastNotifier.message(List.of(vacancy(title)));

        assertEquals(title, message);
        assertEquals(200, message.length());
        assertFalse(message.endsWith(ELLIPSIS));
    }

    @Test
    void messageTruncatesAtMaxLengthIncludingEllipsis() {
        String message = WindowsToastNotifier.message(List.of(vacancy("a".repeat(201))));

        assertEquals("a".repeat(199) + ELLIPSIS, message);
        assertEquals(200, message.length());
    }

    @Test
    void messageTruncatesCombinedLongTitlesAndDropsExtraVacancies() {
        String message = WindowsToastNotifier.message(List.of(
                vacancy("A".repeat(75)),
                vacancy("B".repeat(75)),
                vacancy("C".repeat(75)),
                vacancy("ZZZ")));

        assertEquals(200, message.length());
        assertTrue(message.endsWith(ELLIPSIS));
        assertTrue(message.startsWith("A".repeat(10)));
        assertFalse(message.contains("ZZZ"));
    }

    @Test
    void messageDoesNotSplitSurrogatePairAtTruncationBoundary() {
        String title = "a".repeat(198) + "\uD83D\uDE00" + "b".repeat(10);

        String message = WindowsToastNotifier.message(List.of(vacancy(title)));

        assertEquals("a".repeat(198) + ELLIPSIS, message);
        assertEquals(199, message.length());
        for (int i = 0; i < message.length(); i++) {
            assertFalse(Character.isHighSurrogate(message.charAt(i)) && !(i + 1 < message.length()
                    && Character.isLowSurrogate(message.charAt(i + 1))), "не должно быть разорванной суррогатной пары");
        }
    }
}
