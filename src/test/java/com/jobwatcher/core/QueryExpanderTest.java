package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryExpanderTest {
    private static AppConfig.Query query(String text, boolean expandLevels) {
        return new AppConfig.Query(text, expandLevels);
    }

    @Test
    void expandsLevelQueryIntoNarrowAndBroadVariants() {
        List<String> result = QueryExpander.expand(
                List.of(query("middle java разработчик", true)),
                List.of("junior", "middle", "senior"));

        assertEquals(List.of("middle java разработчик", "java разработчик"), result);
    }

    @Test
    void doesNotExpandWhenExpandLevelsIsDisabled() {
        List<String> result = QueryExpander.expand(
                List.of(query("Middle Java", false)),
                List.of("middle", "senior"));

        assertEquals(List.of("middle java"), result);
    }

    @Test
    void doesNotExpandWhenWordsListIsEmptyOrBlank() {
        assertEquals(List.of("middle java"),
                QueryExpander.expand(List.of(query("middle java", true)), List.of()));

        assertEquals(List.of("middle java"),
                QueryExpander.expand(List.of(query("middle java", true)), Arrays.asList(null, "", "   ")));
    }

    @Test
    void normalizesCaseAndWhitespace() {
        List<String> result = QueryExpander.expand(
                List.of(query("  Middle\tJAVA  ", true)),
                List.of("  MIDDLE  "));

        assertEquals(List.of("middle java", "java"), result);
    }

    @Test
    void matchesWholeWordsOnly() {
        List<String> words = List.of("middle");

        assertEquals(List.of("middleware java"),
                QueryExpander.expand(List.of(query("middleware java", true)), words));

        assertEquals(List.of("java middle", "java"),
                QueryExpander.expand(List.of(query("java middle", true)), words));
    }

    @Test
    void removesSeveralLevelWords() {
        List<String> result = QueryExpander.expand(
                List.of(query("middle senior java", true)),
                List.of("middle", "senior"));

        assertEquals(List.of("middle senior java", "java"), result);
    }

    @Test
    void keepsOriginalQueryWhenOnlyLevelWordWasPresent() {
        List<String> result = QueryExpander.expand(
                List.of(query("middle", true)),
                List.of("middle"));

        assertEquals(List.of("middle"), result);
    }

    @Test
    void deduplicatesOriginalsAndBroadVariants() {
        List<String> result = QueryExpander.expand(
                List.of(
                        query("MIDDLE   Java", true),
                        query("middle java", false),
                        query("java", false),
                        query("  middle\tjava ", true)),
                List.of("middle"));

        assertEquals(List.of("middle java", "java"), result);
    }

    @Test
    void narrowQueryGoesBeforePreviouslyDefinedBroadOriginal() {
        List<String> result = QueryExpander.expand(
                List.of(query("java developer", true), query("middle java developer", true)),
                List.of("middle"));

        assertEquals(List.of("middle java developer", "java developer"), result);
    }

    @Test
    void sharesBroadVariantAcrossDifferentNarrowQueries() {
        List<String> result = QueryExpander.expand(
                List.of(query("middle java", true), query("senior java", true)),
                List.of("middle", "senior"));

        assertEquals(List.of("middle java", "senior java", "java"), result);
    }

    @Test
    void ignoresEmptyAndNullQueries() {
        List<String> result = QueryExpander.expand(
                List.of(query("", true), query("   ", false), query(null, true)),
                List.of("middle"));

        assertTrue(result.isEmpty());
    }

    @Test
    void returnsEmptyListForEmptyQueries() {
        assertTrue(QueryExpander.expand(List.of(), List.of("middle")).isEmpty());
    }
}
