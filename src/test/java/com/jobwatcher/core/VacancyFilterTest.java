package com.jobwatcher.core;

import com.jobwatcher.config.AppConfig;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VacancyFilterTest {
    private static Vacancy vacancy(String title, String company, String city, String skills) {
        return new Vacancy("hh", "1", title, company, "100 RUB", city,
                Instant.parse("2026-01-01T00:00:00Z"), "https://hh.ru/vacancy/1", "java", "middle", skills);
    }

    private static AppConfig.Filters filters(List<String> include, List<String> exclude, List<String> excludeCompanies) {
        return new AppConfig.Filters(include, exclude, excludeCompanies);
    }

    @Test
    void emptyFiltersMatchAnyVacancy() {
        assertTrue(VacancyFilter.matches(
                vacancy("Java Developer", "Acme", "Moscow", "Java"),
                filters(List.of(), List.of(), List.of())));
    }

    @Test
    void allBlankIncludeKeywordsMatchAnyVacancy() {
        assertTrue(VacancyFilter.matches(
                vacancy("QA Engineer", "Acme", "Moscow", "Selenium"),
                filters(List.of("", "   "), List.of(), List.of())));
    }

    @Test
    void blankIncludeKeywordsAreIgnoredWhenSomeAreNonBlank() {
        AppConfig.Filters include = filters(List.of("", "  java  ", "   "), List.of(), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Python Developer", "Acme", "Moscow", ""), include));
    }

    @Test
    void includeKeywordsMatchTitleCaseInsensitively() {
        assertTrue(VacancyFilter.matches(
                vacancy("Senior Java Developer", "Acme", "Moscow", ""),
                filters(List.of("JAVA"), List.of(), List.of())));
    }

    @Test
    void includeKeywordsMatchOnlyTitleNotCompanyOrSkills() {
        AppConfig.Filters includeJava = filters(List.of("java"), List.of(), List.of());

        assertFalse(VacancyFilter.matches(vacancy("Developer", "Java Corp", "Moscow", ""), includeJava));
        assertFalse(VacancyFilter.matches(vacancy("Developer", "Acme", "Moscow", "Java, Spring"), includeJava));
        assertFalse(VacancyFilter.matches(vacancy("Developer", null, "Moscow", "SPRING, KAFKA"),
                filters(List.of("kafka"), List.of(), List.of())));
        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", "Spring"), includeJava));
    }

    @Test
    void includeKeywordsRequireAtLeastOneMatch() {
        AppConfig.Filters include = filters(List.of("java", "kotlin"), List.of(), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Kotlin Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Python Developer", "Acme", "Moscow", "Django"), include));
    }

    @Test
    void includeKeywordsDoNotMatchCityQuerySalaryOrUrl() {
        Vacancy vacancy = new Vacancy("hh", "1", "Developer", "Acme", "java salary", "Java City",
                Instant.parse("2026-01-01T00:00:00Z"), "https://hh.ru/vacancy/java", "java", "-", "Spring");

        assertFalse(VacancyFilter.matches(vacancy, filters(List.of("java"), List.of(), List.of())));
    }

    @Test
    void includeKeywordMatchesNormalizedWhitespace() {
        assertTrue(VacancyFilter.matches(
                vacancy("Java   Developer", "Acme", "Moscow", ""),
                filters(List.of("  java   developer "), List.of(), List.of())));
    }

    @Test
    void includePhraseMatchesOnlyContiguousWords() {
        AppConfig.Filters include = filters(List.of("java developer"), List.of(), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Senior Java   Developer", "Acme", "Moscow", ""), include));
        assertTrue(VacancyFilter.matches(vacancy("Java\tDeveloper (remote)", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Java Senior Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("JavaScript Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Java Developer2", "Acme", "Moscow", ""), include));
    }

    @Test
    void includeKeywordRequiresUnicodeLetterDigitUnderscoreBoundaries() {
        AppConfig.Filters include = filters(List.of("java"), List.of(), List.of());

        assertFalse(VacancyFilter.matches(vacancy("JavaScript Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Java2 Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("2Java Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Java_Developer", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Javaразработчик", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("разработчикJava", "Acme", "Moscow", ""), include));

        assertTrue(VacancyFilter.matches(vacancy("Java-разработчик", "Acme", "Moscow", ""), include));
        assertTrue(VacancyFilter.matches(vacancy("Инженер (Java)", "Acme", "Moscow", ""), include));
        assertTrue(VacancyFilter.matches(vacancy("Java/Spring", "Acme", "Moscow", ""), include));
        assertTrue(VacancyFilter.matches(vacancy("Java.", "Acme", "Moscow", ""), include));
    }

    @Test
    void includeCyrillicKeywordRequiresUnicodeBoundaries() {
        AppConfig.Filters include = filters(List.of("джава"), List.of(), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Джава-разработчик", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Джаваскрипт", "Acme", "Moscow", ""), include));
        assertFalse(VacancyFilter.matches(vacancy("Java джава2", "Acme", "Moscow", ""), include));
    }

    @Test
    void excludeKeywordsRejectTitleCaseInsensitively() {
        assertFalse(VacancyFilter.matches(
                vacancy("Senior Java Intern", "Acme", "Moscow", "Java"),
                filters(List.of("java"), List.of("INTERN"), List.of())));
    }

    @Test
    void excludeKeywordsMatchBySubstringAndDoNotRequireWordBoundary() {
        assertFalse(VacancyFilter.matches(
                vacancy("Senior Internship Program", "Acme", "Moscow", ""),
                filters(List.of(), List.of("intern"), List.of())));
        assertFalse(VacancyFilter.matches(
                vacancy("JavaScript Developer", "Acme", "Moscow", ""),
                filters(List.of(), List.of("java"), List.of())));
        assertFalse(VacancyFilter.matches(
                vacancy("Senior   Java Developer", "Acme", "Moscow", ""),
                filters(List.of(), List.of("  java   developer "), List.of())));
    }

    @Test
    void excludeKeywordsApplyOnlyToTitle() {
        assertTrue(VacancyFilter.matches(
                vacancy("Developer", "Java Corp", "Moscow", "Java"),
                filters(List.of(), List.of("java"), List.of())));
    }

    @Test
    void excludeCompaniesRejectVacancyCaseInsensitively() {
        assertFalse(VacancyFilter.matches(
                vacancy("Java Developer", "Bad Corp", "Moscow", "Java"),
                filters(List.of("java"), List.of(), List.of("BAD"))));

        assertTrue(VacancyFilter.matches(
                vacancy("Java Developer", "Good Corp", "Moscow", "Java"),
                filters(List.of("java"), List.of(), List.of("bad"))));
    }

    @Test
    void excludeCompaniesMatchBySubstring() {
        assertFalse(VacancyFilter.matches(
                vacancy("Java Developer", "Very Bad Company LLC", "Moscow", ""),
                filters(List.of(), List.of(), List.of("bad"))));
    }

    @Test
    void excludeCompaniesApplyOnlyToCompany() {
        assertTrue(VacancyFilter.matches(
                vacancy("Bad Corp Developer", "Good Corp", "Moscow", ""),
                filters(List.of(), List.of(), List.of("bad"))));
    }

    @Test
    void blankExcludeKeywordsAndCompaniesAreIgnored() {
        assertTrue(VacancyFilter.matches(
                vacancy("Java Developer", "Acme", "Moscow", ""),
                filters(List.of(), List.of("", "   "), List.of("", "  "))));
    }

    @Test
    void handlesNullFieldsSafely() {
        Vacancy vacancy = new Vacancy("hh", "1", null, null, null, null, null, null, null, null, null);

        assertTrue(VacancyFilter.matches(vacancy, filters(List.of(), List.of(), List.of())));
        assertFalse(VacancyFilter.matches(vacancy, filters(List.of("java"), List.of(), List.of())));
        assertTrue(VacancyFilter.matches(vacancy, filters(List.of(), List.of("java"), List.of("bad"))));
    }

    private static AppConfig.Category category(List<String> include, List<String> exclude) {
        return new AppConfig.Category("java", "Java", List.of(new AppConfig.Query("java", false)),
                include, exclude);
    }

    @Test
    void categoryOverloadUsesCategoryIncludeAndExcludeLists() {
        AppConfig.Category java = category(List.of("java"), List.of("intern"));
        AppConfig.Category support = category(List.of("*support*"), List.of("junior", "l1"));

        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", ""), java, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Java Intern", "Acme", "Moscow", ""), java, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Python Developer", "Acme", "Moscow", ""), java, List.of()));

        assertTrue(VacancyFilter.matches(vacancy("Support Engineer L3", "Acme", "Moscow", ""), support, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Junior Support Engineer", "Acme", "Moscow", ""), support, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("L1 Support", "Acme", "Moscow", ""), support, List.of()));
    }

    @Test
    void categoryOverloadAppliesGlobalExcludeCompanies() {
        AppConfig.Category any = category(List.of(), List.of());

        assertFalse(VacancyFilter.matches(vacancy("Java Developer", "Bad Corp", "Moscow", ""),
                any, List.of("bad")));
        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Good Corp", "Moscow", ""),
                any, List.of("bad")));
    }

    @Test
    void categoryIncludeWildcardMatchesCaseInsensitivelyWithinTitle() {
        AppConfig.Category support = category(List.of("*support*", "*L3*"), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Technical Support Specialist", "Acme", "Moscow", ""), support, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("L3 Engineer", "Acme", "Moscow", ""), support, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", ""), support, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Developer", "Support Corp", "Moscow", ""), support, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Developer", "Acme", "Moscow", "Support, L3"), support, List.of()));
    }

    @Test
    void wildcardIncludeHonorsUnicodeBoundaries() {
        AppConfig.Category prefix = category(List.of("java*"), List.of());
        AppConfig.Category suffix = category(List.of("*java"), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", ""), prefix, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("JavaScript Developer", "Acme", "Moscow", ""), prefix, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("2Java Developer", "Acme", "Moscow", ""), prefix, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("Javaразработчик", "Acme", "Moscow", ""), prefix, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("Java-разработчик", "Acme", "Moscow", ""), prefix, List.of()));

        assertTrue(VacancyFilter.matches(vacancy("Senior Java", "Acme", "Moscow", ""), suffix, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", ""), suffix, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("ДжаваJava", "Acme", "Moscow", ""), suffix, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("JavaScript Developer", "Acme", "Moscow", ""), suffix, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Java2 Developer", "Acme", "Moscow", ""), suffix, List.of()));
    }

    @Test
    void wildcardIncludeWithInnerAndRepeatedStarsMatchesNormalizedTitle() {
        AppConfig.Category phrase = category(List.of("java*developer"), List.of());
        AppConfig.Category repeated = category(List.of("**java**"), List.of());
        AppConfig.Category spaced = category(List.of("  *support   engineer* "), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Java Senior Developer", "Acme", "Moscow", ""), phrase, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("Java2 Developer", "Acme", "Moscow", ""), phrase, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("JavaScript Engineer", "Acme", "Moscow", ""), phrase, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("Java Developer", "Acme", "Moscow", ""), repeated, List.of()));
        assertTrue(VacancyFilter.matches(vacancy("Senior   Support   Engineer L3", "Acme", "Moscow", ""),
                spaced, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Support Lead Engineer", "Acme", "Moscow", ""), spaced, List.of()));
    }

    @Test
    void categoryWithOnlyBlankIncludeKeywordsMatchesAnyTitle() {
        AppConfig.Category any = category(List.of("", "   ", "*"), List.of());

        assertTrue(VacancyFilter.matches(vacancy("Python Developer", "Acme", "Moscow", ""), any, List.of()));
        assertFalse(VacancyFilter.matches(vacancy("Python Developer", "Acme", "Moscow", ""),
                new AppConfig.Category("x", "X", List.of(), List.of(), List.of("python")), List.of()));
    }

    @Test
    void categoryOverloadHandlesNullVacancyFields() {
        Vacancy vacancy = new Vacancy("hh", "1", null, null, null, null, null, null, null, null, null);
        AppConfig.Category empty = category(List.of(), List.of());
        AppConfig.Category java = category(List.of("java"), List.of());

        assertTrue(VacancyFilter.matches(vacancy, empty, List.of("bad")));
        assertFalse(VacancyFilter.matches(vacancy, java, List.of()));
    }
}
