package com.jobwatcher.source;

import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HhSourceParseHtmlTest {
    private static final String BASE = "https://tyumen.hh.ru/search/vacancy?text=java";

    @Test
    void parsesFullVacancyCard() {
        String html = """
                <html><body>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/123?from=serp">
                    <span data-qa="serp-item__title-text">Senior Java Developer</span>
                  </a>
                  <div data-qa="vacancy-serp__vacancy-employer">
                    <a href="/employer/1">Wrong Company</a>
                    <span data-qa="vacancy-serp__vacancy-employer-text">Acme</span>
                  </div>
                  <div data-qa="vacancy-serp__vacancy-address">  Tyumen  </div>
                  <div data-qa="vacancy-serp__vacancy-compensation">100 000 RUB</div>
                  <div data-qa="vacancy-serp__vacancy_snippet_requirement">Spring, Kafka</div>
                </article>
                </body></html>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "middle java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("hh", vacancy.source());
        assertEquals("123", vacancy.externalId());
        assertEquals("Senior Java Developer", vacancy.title());
        assertEquals("Acme", vacancy.company());
        assertEquals("100 000 RUB", vacancy.salary());
        assertEquals("Tyumen", vacancy.city());
        assertNull(vacancy.publishedAt());
        assertEquals("https://tyumen.hh.ru/vacancy/123", vacancy.url());
        assertEquals("middle java", vacancy.query());
        assertEquals("senior", vacancy.level());
        assertEquals("", vacancy.skills());
    }

    @Test
    void fallsBackToAnchorTitleEmployerAnchorAndCanonicalAbsoluteUrl() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://hh.ru/vacancy/456/?utm_source=list">Fallback Title</a>
                  <div data-qa="vacancy-serp__vacancy-employer"><a href="/employer/9">Fallback Co</a></div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        Vacancy vacancy = result.get(0);
        assertEquals("456", vacancy.externalId());
        assertEquals("Fallback Title", vacancy.title());
        assertEquals("Fallback Co", vacancy.company());
        assertEquals("", vacancy.city());
        assertEquals("", vacancy.salary());
        assertNull(vacancy.publishedAt());
        assertEquals("https://hh.ru/vacancy/456", vacancy.url());
        assertEquals("java", vacancy.query());
        assertEquals("\u2014", vacancy.level());
        assertEquals("", vacancy.skills());
    }

    @Test
    void ignoresPlainSpanSalaryAndDoesNotDeriveLevelFromQuery() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/7">Java Developer</a>
                  <span>150 000 RUB</span>
                  <div>200 000 \u20bd</div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "middle java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
        assertEquals("\u2014", result.get(0).level());
    }

    @Test
    void extractsSalaryFromCompensationBlock() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/17">Java Developer</a>
                  <div data-qa="vacancy-serp__vacancy-compensation">\u043e\u0442 180 000 RUB</div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("\u043e\u0442 180 000 RUB", result.get(0).salary());
        assertEquals("\u2014", result.get(0).level());
    }

    @Test
    void extractsSalaryFromStructurallyRelatedDataValueElement() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <div class="vacancy-info--abc">
                    <span class="vacancy-name-wrapper--abc">
                      <a data-qa="serp-item__title" href="/vacancy/8">Java Developer</a>
                    </span>
                    <div class="magritte-v-spacing___xyz"></div>
                    <div class="compensation">
                      <span>\u043e\u0442 200 000 RUB<data value="200000"></data><data value="RUB"></data></span>
                    </div>
                  </div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("\u043e\u0442 200 000 RUB", result.get(0).salary());
    }

    @Test
    void ignoresDataValueOutsideCompensationStructure() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <div class="vacancy-info--abc">
                    <span class="vacancy-name-wrapper--abc">
                      <a data-qa="serp-item__title" href="/vacancy/20">Java Developer</a>
                    </span>
                    <div class="unrelated">
                      <span>200 000 RUB<data value="200000"></data><data value="RUB"></data></span>
                    </div>
                  </div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
    }

    @Test
    void ignoresCompensationStructureWithoutCurrencyData() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <div class="vacancy-info--abc">
                    <span class="vacancy-name-wrapper--abc">
                      <a data-qa="serp-item__title" href="/vacancy/21">Java Developer</a>
                    </span>
                    <div class="magritte-v-spacing___xyz"></div>
                    <div class="compensation">
                      <span>200 000 RUB<data value="200000"></data></span>
                    </div>
                  </div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
    }

    @Test
    void ignoresDataValueWhenSalaryTextIsInUnrelatedElement() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/18">Java Developer</a>
                  <div><data value="200000"></data></div>
                  <div><span>\u043e\u0442 200 000 RUB</span></div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
    }

    @Test
    void ignoresSalaryFromTitleOrCompanyText() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/19">Java Developer 100 000 RUB</a>
                  <div data-qa="vacancy-serp__vacancy-employer">
                    <span data-qa="vacancy-serp__vacancy-employer-text">Acme 200 000 \u20bd</span>
                  </div>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("", result.get(0).salary());
    }

    @Test
    void skipsCardsWithForeignHostsAndUserInfo() {
        String html = """
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://evil.example/vacancy/71">Foreign</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://hh.ru.evil.example/vacancy/72">Suffix Trap</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://hh.ru@evil.example/vacancy/73">User Info</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://other.hh.ru/vacancy/74">Allowed Subdomain</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="https://hh.ru/vacancy/75">Allowed</a>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(List.of("74", "75"), result.stream().map(Vacancy::externalId).toList());
    }

    @Test
    void skipsCardsWithoutValidTitleOrLink() {
        String html = """
                <article data-qa="vacancy-serp__vacancy"><div>No anchor</div></article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/abc">Non numeric id</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/employer/1">Wrong path</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="">Empty href</a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/9">   </a>
                </article>
                <article data-qa="vacancy-serp__vacancy">
                  <a data-qa="serp-item__title" href="/vacancy/10/">Valid</a>
                </article>
                """;

        List<Vacancy> result = HhSource.parseHtml(html, BASE, "java");

        assertEquals(1, result.size());
        assertEquals("10", result.get(0).externalId());
        assertEquals("Valid", result.get(0).title());
        assertEquals("https://tyumen.hh.ru/vacancy/10", result.get(0).url());
    }

    @Test
    void returnsEmptyListWhenNoCardsPresent() {
        assertTrue(HhSource.parseHtml("<html><body><div>Nothing</div></body></html>", BASE, "java").isEmpty());
        assertTrue(HhSource.parseHtml("", BASE, "java").isEmpty());
    }
}
