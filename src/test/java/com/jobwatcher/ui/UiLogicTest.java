package com.jobwatcher.ui;

import com.jobwatcher.config.AppConfig.UiSettings;
import com.jobwatcher.config.ConfigLoader;
import com.jobwatcher.model.StoredVacancy;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiLogicTest {
    private static final Instant OLD = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant RECENT = OLD.plusSeconds(60);
    private static final Set<String> JAVA = Set.of("java");
    private static final Set<String> HH = Set.of("hh");

    @Test
    void formatsIntervalsWithoutZeroParts() {
        assertEquals("—", UiLogic.formatInterval(null));
        assertEquals("0 с", UiLogic.formatInterval(Duration.ZERO));
        assertEquals("15 с", UiLogic.formatInterval(Duration.ofSeconds(15)));
        assertEquals("10 мин", UiLogic.formatInterval(Duration.ofMinutes(10)));
        assertEquals("10 мин 9 с", UiLogic.formatInterval(Duration.ofMinutes(10).plusSeconds(9)));
        assertEquals("24 ч", UiLogic.formatInterval(Duration.ofDays(1)));
        assertEquals("2 ч 5 с", UiLogic.formatInterval(Duration.ofHours(2).plusSeconds(5)));
        assertEquals("2 ч 3 мин 5 с", UiLogic.formatInterval(Duration.ofHours(2).plusMinutes(3).plusSeconds(5)));
    }

    @Test
    void formatsEffectiveIntervalAsValidInputWithoutRounding() {
        assertEquals("", UiLogic.intervalEditText(null));
        assertEditableInterval("2d", Duration.ofDays(2));
        assertEditableInterval("12h", Duration.ofHours(12));
        assertEditableInterval("90m", Duration.ofMinutes(90));
        assertEditableInterval("75s", Duration.ofSeconds(75));
    }

    private static void assertEditableInterval(String expected, Duration interval) {
        String text = UiLogic.intervalEditText(interval);
        assertEquals(expected, text);
        assertEquals(interval, ConfigLoader.parseInterval(text, null));
    }

    @Test
    void sortsDatesChronologicallyWithNullFirstInAscendingOrder() {
        var dates = new ArrayList<>(Arrays.asList(RECENT, null, OLD));
        dates.sort(UiLogic.dateComparator());
        assertEquals(Arrays.asList(null, OLD, RECENT), dates);
    }

    @Test
    void sortsNewestFirstAndNullLastWhenDescending() {
        var dates = new ArrayList<>(Arrays.asList(OLD, null, RECENT));
        dates.sort(UiLogic.dateComparator().reversed());
        assertEquals(Arrays.asList(RECENT, OLD, null), dates);
    }

    @Test
    void matchesOnlyWhenBothCategoryAndSourceAreSelected() {
        assertTrue(UiLogic.matches(vacancy("new", true, "java", "hh"), true, JAVA, HH));
        assertFalse(UiLogic.matches(vacancy("sql", true, "sql", "hh"), false, JAVA, HH));
        assertFalse(UiLogic.matches(vacancy("habr", true, "java", "habr"), false, JAVA, HH));
    }

    @Test
    void matchesViewedRowsOnlyWhenOnlyNewIsOff() {
        StoredVacancy viewed = vacancy("viewed", false, "java", "hh");
        assertFalse(UiLogic.matches(viewed, true, JAVA, HH));
        assertTrue(UiLogic.matches(viewed, false, JAVA, HH));
    }

    @Test
    void rejectsEmptySelectionsAndMissingIds() {
        StoredVacancy row = vacancy("new", true, "java", "hh");
        assertFalse(UiLogic.matches(row, false, Set.of(), HH));
        assertFalse(UiLogic.matches(row, false, JAVA, Set.of()));
        assertFalse(UiLogic.matches(vacancy("uncategorized", true, null, "hh"), false, JAVA, HH));
        assertFalse(UiLogic.matches(vacancy("no-source", true, "java", null), false, JAVA, HH));
    }

    @Test
    void marksOnlyNewRowsInMixedSelectionInInputOrder() {
        assertEquals(new UiLogic.MarkAction(true, List.of("habr:2", "hh:1")), UiLogic.markAction(List.of(
                vacancy("seen", false, "java", "hh"), vacancy("2", true, "java", "habr"),
                vacancy("1", true, "java", "hh"))));
    }

    @Test
    void marksNewSelectionViewed() {
        assertEquals(new UiLogic.MarkAction(true, List.of("hh:1")),
                UiLogic.markAction(List.of(vacancy("1", true, "java", "hh"))));
    }

    @Test
    void marksEntirelyViewedSelectionUnviewedInInputOrder() {
        assertEquals(new UiLogic.MarkAction(false, List.of("habr:2", "hh:1")), UiLogic.markAction(List.of(
                vacancy("2", false, "java", "habr"), vacancy("1", false, "java", "hh"))));
    }

    @Test
    void emptySelectionKeepsDefaultActionWithNoKeys() {
        assertEquals(new UiLogic.MarkAction(true, List.of()), UiLogic.markAction(List.of()));
    }

    @Test
    void resolvesKnownUnknownAndMissingCategoryLabels() {
        Map<String, String> labels = Map.of("java", "Java / JVM");
        assertEquals("Java / JVM", UiLogic.categoryLabel("java", labels));
        assertEquals("legacy", UiLogic.categoryLabel("legacy", labels));
        assertEquals("—", UiLogic.categoryLabel(null, labels));
        assertEquals("—", UiLogic.categoryLabel("  ", labels));
    }

    @Test
    void keepsConfiguredOrderAndDoesNotDuplicateCurrentInterval() {
        UiSettings settings = settings(60, 10);
        List<Duration> configured = List.of(Duration.ofHours(1), Duration.ofMinutes(10));
        assertEquals(configured, UiLogic.intervalOptions(settings, null));
        assertEquals(configured, UiLogic.intervalOptions(settings, Duration.ofMinutes(10)));
        assertTrue(UiLogic.intervalOptions(settings(), null).isEmpty());
    }

    @Test
    void appendsActiveOverrideMissingFromNewConfiguration() {
        Duration override = Duration.ofSeconds(75);
        assertEquals(List.of(Duration.ofMinutes(25), Duration.ofMinutes(45), override),
                UiLogic.intervalOptions(settings(25, 45), override));
        assertEquals(List.of(override), UiLogic.intervalOptions(settings(), override));
    }

    @Test
    void levelCatalogDeduplicatesAliasesAndKeepsInternCompatibleWithDetectedJunior() {
        assertEquals(List.of("middle", "junior", "lead", "none"),
                UiLogic.levelCatalog(List.of("мидл", "MIDDLE", "стажёр", "junior", "ведущий", "unknown")));
    }

    @Test
    void levelFilterMatchesSeveralLevelsAndUngradedOrEverythingWhenEmpty() {
        assertTrue(UiLogic.matchesLevel("Middle", Set.of("middle")));
        assertFalse(UiLogic.matchesLevel("senior", Set.of("middle")));
        assertTrue(UiLogic.matchesLevel("senior", Set.of("middle", "senior")));
        assertTrue(UiLogic.matchesLevel("—", Set.of("none")));
        assertTrue(UiLogic.matchesLevel(" ", Set.of("none")));
        assertTrue(UiLogic.matchesLevel(null, Set.of()));
        assertFalse(UiLogic.matchesLevel(null, Set.of("middle")));
    }

    @Test
    void combinesAllFourFilters() {
        var vacancy = new Vacancy("hh", "1", "Java", "", "", "", OLD, "", "java", "middle", "", "java");
        var row = new StoredVacancy(vacancy, OLD, OLD, true);
        assertTrue(UiLogic.matches(row, true, JAVA, HH, Set.of("middle")));
        assertFalse(UiLogic.matches(row, true, JAVA, HH, Set.of("lead")));
        assertFalse(UiLogic.matches(row, true, JAVA, Set.of("habr"), Set.of("middle")));
        assertFalse(UiLogic.matches(row, true, Set.of("other"), HH, Set.of("middle")));
        assertFalse(UiLogic.matches(new StoredVacancy(vacancy, OLD, OLD, false), true, JAVA, HH, Set.of("middle")));
    }

    @Test
    void hidesOnlyKnownOptionalColumns() {
        assertEquals(List.of("query", "level"), com.jobwatcher.config.TablePreferences.normalizeHidden(
                List.of("title", "unknown", "query", "QUERY", "level")));
        assertEquals(9, com.jobwatcher.config.TablePreferences.normalizeHidden(
                com.jobwatcher.config.TablePreferences.COLUMN_IDS).size());
    }

    @Test
    void companyFilterUsesExactTrimmedNamesAndExplicitEmptyCompany() {
        assertTrue(UiLogic.matchesCompany("  Example, LLC  ", Set.of("Example, LLC", "Other")));
        assertFalse(UiLogic.matchesCompany("example, LLC", Set.of("Example, LLC")));
        assertTrue(UiLogic.matchesCompany(null, Set.of("")));
        assertTrue(UiLogic.matchesCompany("  ", Set.of("")));
        assertFalse(UiLogic.matchesCompany("Example", Set.of("")));
        assertTrue(UiLogic.matchesCompany("Example", Set.of()));
        assertEquals(List.of("Acme", ""), com.jobwatcher.config.TablePreferences.normalizeCompanies(List.of(" Acme ", " ", "Acme")));
    }

    @Test
    void companyFilterCombinesWithLevelAndExistingSelections() {
        var vacancy = new Vacancy("hh", "1", "Java", " Example ", "", "", OLD, "", "java", "middle", "", "java");
        var row = new StoredVacancy(vacancy, OLD, OLD, true);
        assertTrue(UiLogic.matches(row, true, JAVA, HH, Set.of("middle"), Set.of("Example")));
        assertFalse(UiLogic.matches(row, true, JAVA, HH, Set.of("middle"), Set.of("example")));
        assertFalse(UiLogic.matches(row, true, JAVA, HH, Set.of("senior"), Set.of("Example")));
    }

    @Test
    void pollingButtonRemainsEnabledAndSwitchesToCancel() {
        var idle = UiLogic.pollButton(false, true);
        assertEquals("Обновить список", idle.label());
        assertFalse(idle.cancel());
        var running = UiLogic.pollButton(true, true);
        assertEquals("Остановить поиск", running.label());
        assertTrue(running.enabled());
        assertTrue(running.cancel());
        assertFalse(UiLogic.pollButton(false, false).enabled());
    }

    private static UiSettings settings(Integer... intervals) {
        return new UiSettings(List.of(intervals), 100, 1000, 700);
    }

    private static StoredVacancy vacancy(String id, boolean isNew, String category, String source) {
        var vacancy = new Vacancy(source, id, "Java", "", "", "", OLD, "", "java", "—", "", category);
        return new StoredVacancy(vacancy, OLD, OLD, isNew);
    }
}
