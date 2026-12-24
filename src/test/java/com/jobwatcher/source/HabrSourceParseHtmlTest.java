package com.jobwatcher.source;

import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HabrSourceParseHtmlTest {
    private static final String BASE = "https://career.habr.com/vacancies?q=java&page=2";
    private static final String RUBLE = "\u20BD";

    @Test
    void parsesFullVacancyCard() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/42?utm_source=list">Senior Java Developer</a>
                  <div class="vacancy-card__company"><a href="/companies/acme">Acme</a></div>
                  <div class="vacancy-card__date"><time datetime="2026-12-20T10:15:30+03:00">20 Dec</time></div>
                  <div class="vacancy-card__meta">
                    <span class="basic-chip">
                      <svg class="svg-icon svg-icon--icon-grade"></svg>
                      <span class="chip-with-icon__text">Senior</span>
                    </span>
                    <span class="basic-chip">
                      <svg class="svg-icon svg-icon--icon-placemark"></svg>
                      <span class="chip-with-icon__text">Moscow</span>
                    </span>
                  </div>
                  <div class="vacancy-card__salary">250 000 RUBLE</div>
                  <div class="vacancy-card__skills">
                    <a href="/skills/1">Java</a>
                    <span class="basic-chip">Spring</span>
                  </div>
                </div>
                """.replace("RUBLE", RUBLE);

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "middle java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("habr", vacancy.source());
        assertEquals("42", vacancy.externalId());
        assertEquals("Senior Java Developer", vacancy.title());
        assertEquals("Acme", vacancy.company());
        assertEquals("250 000 " + RUBLE, vacancy.salary());
        assertEquals("Moscow", vacancy.city());
        assertEquals(Instant.parse("2026-12-20T07:15:30Z"), vacancy.publishedAt());
        assertEquals("https://career.habr.com/vacancies/42", vacancy.url());
        assertEquals("middle java", vacancy.query());
        assertEquals("senior", vacancy.level());
        assertEquals("Java, Spring", vacancy.skills());
    }

    @Test
    void parsesBareChipTextsWithFirstLevelChipAsGradeAndRestAsCities() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/43">Java Developer</a>
                  <div class="vacancy-card__meta">
                    <span class="chip-with-icon__text">Middle</span>
                    <span class="chip-with-icon__text">Moscow</span>
                    <span class="chip-with-icon__text">Remote</span>
                    <span class="chip-with-icon__text">Moscow</span>
                  </div>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("Moscow, Remote", vacancy.city());
        assertEquals("middle", vacancy.level());
        assertEquals("", vacancy.salary());
        assertEquals("", vacancy.company());
        assertEquals("", vacancy.skills());
        assertNull(vacancy.publishedAt());
    }

    @Test
    void treatsAllBareChipTextsAsCitiesWhenFirstChipIsNotALevel() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/48">Java Developer</a>
                  <div class="vacancy-card__meta">
                    <span class="chip-with-icon__text">Moscow</span>
                    <span class="chip-with-icon__text">Remote</span>
                  </div>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("Moscow, Remote", result.get(0).city());
        assertEquals("\u2014", result.get(0).level());
    }

    @Test
    void ignoresPredictedSalary() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/44">Java Developer</a>
                  <div class="vacancy-card__meta">
                    <span class="predicted-salary">150 000 RUBLE</span>
                  </div>
                </div>
                """.replace("RUBLE", RUBLE);

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
    }

    @Test
    void ignoresSalaryWhenNoSalaryMarkerPresent() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/45">Java Developer</a>
                  <div class="vacancy-card__meta vacancy-card__meta--noSalary">No salary</div>
                  <div class="vacancy-card__salary">100 000 RUBLE</div>
                </div>
                """.replace("RUBLE", RUBLE);

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
    }

    @Test
    void extractsSalaryFromBasicSalaryBlock() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/46">Java Developer</a>
                  <div class="basic-salary">175 000 RUBLE</div>
                </div>
                """.replace("RUBLE", RUBLE);

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("175 000 " + RUBLE, result.get(0).salary());
    }

    @Test
    void ignoresGenericMetaSalaryText() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/47">Java Developer</a>
                  <div class="vacancy-card__meta"><span>Salary: 150 000 RUBLE</span></div>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/49">Java Developer</a>
                  <div class="vacancy-card__meta"><span>150 000 RUBLE</span></div>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/52">Java Developer</a>
                  <div>150 000 RUBLE</div>
                </div>
                """.replace("RUBLE", RUBLE);

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(3, result.size());
        for (Vacancy vacancy : result) {
            assertEquals("", vacancy.salary());
        }
    }

    @Test
    void fallsBackToCompanyTextAndKeepsUnknownDateNull() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/50">Java Developer</a>
                  <div class="vacancy-card__company">Fallback LLC</div>
                  <div class="vacancy-card__date"><time datetime="not-a-date">soon</time></div>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "lead java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("Fallback LLC", vacancy.company());
        assertNull(vacancy.publishedAt());
        assertEquals("\u2014", vacancy.level());
        assertEquals("", vacancy.salary());
        assertEquals("", vacancy.skills());
    }

    @Test
    void doesNotDeriveLevelFromQueryWhenCardHasNoGrade() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/53">Java Developer</a>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "senior java");

        assertEquals(1, result.size());
        assertEquals("\u2014", result.get(0).level());
    }

    @Test
    void fallsBackToContainerTextForSkills() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/51">Java Developer</a>
                  <div class="vacancy-card__skills">Java, Spring</div>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("Java, Spring", result.get(0).skills());
    }

    @Test
    void skipsCardsWithoutValidTitleOrLinkAndClearsUrlParams() {
        String html = """
                <div class="vacancy-card"><div>No anchor</div></div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/abc">Non numeric id</a>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/users/1">Wrong path</a>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="/vacancies/60">   </a>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="https://career.habr.com/vacancies/61/?utm=1">Valid</a>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("61", vacancy.externalId());
        assertEquals("Valid", vacancy.title());
        assertEquals("https://career.habr.com/vacancies/61", vacancy.url());
        assertEquals("java", vacancy.query());
        assertEquals("\u2014", vacancy.level());
    }

    @Test
    void skipsCardsWithForeignHostsAndUserInfo() {
        String html = """
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="https://evil.example/vacancies/71">Foreign</a>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="https://career.habr.com.evil.example/vacancies/72">Suffix Trap</a>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="https://career.habr.com@evil.example/vacancies/73">User Info</a>
                </div>
                <div class="vacancy-card">
                  <a class="vacancy-card__title-link" href="https://career.habr.com/vacancies/74">Allowed</a>
                </div>
                """;

        List<Vacancy> result = HabrSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("74"), result.stream().map(Vacancy::externalId).toList());
        assertEquals("https://career.habr.com/vacancies/74", result.get(0).url());
    }

    @Test
    void returnsEmptyListWhenNoCardsPresent() {
        assertTrue(HabrSource.parseHtml("<html><body><div>Nothing</div></body></html>", BASE, "java").isEmpty());
        assertTrue(HabrSource.parseHtml("", BASE, "java").isEmpty());
    }
}
