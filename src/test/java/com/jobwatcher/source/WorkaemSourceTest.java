package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkaemSourceTest {
    private static final String BASE = "https://www.workaem.com";
    private static final String ID = "948123ed-4a1b-41c1-88ef-8ba8d5cf8d14";
    private static final String OTHER_ID = "3877c0ad-1eae-4e8f-8b5f-e8288fa8ace7";
    private static final String NEXT = "<li class='ant-pagination-next' aria-disabled='false'></li>";

    @Test
    void parsesServerRenderedCardAndRejectsOffsiteLinks() {
        String html = card(ID, "/jobs/java-developer-948123ed4a1b?utm_source=list")
                + card(OTHER_ID, "https://other.example/jobs/java-3877c0ad1eae");

        var vacancies = WorkaemSource.parseHtml(html, BASE + "/jobs?search=Java", "Java");

        assertEquals(1, vacancies.size());
        var vacancy = vacancies.getFirst();
        assertEquals(ID, vacancy.externalId());
        assertEquals("workaem", vacancy.source());
        assertEquals("Java-разработчик", vacancy.title());
        assertEquals("Example Tech", vacancy.company());
        assertEquals("150 000 ₽", vacancy.salary());
        assertEquals("Москва", vacancy.city());
        assertEquals("senior", vacancy.level());
        assertEquals("Java Spring", vacancy.skills());
        assertEquals(BASE + "/jobs/java-developer-948123ed4a1b", vacancy.url());
        assertEquals("Java", vacancy.query());
        assertNull(vacancy.publishedAt());
        assertNull(vacancy.category());
    }

    @Test
    void preservesQueryAndFiltersAndStopsAtLastPage() throws Exception {
        List<URI> requests = new ArrayList<>();
        String first = card(ID, "/jobs/java-948123ed4a1b");
        var source = new WorkaemSource((uri, userAgent, accept) -> {
            requests.add(uri);
            assertEquals(SourceSupport.BROWSER_USER_AGENT, userAgent);
            return new SourceSupport.Response(200, requests.size() == 1 ? first + NEXT :
                    first + card(OTHER_ID, "/jobs/another-java-3877c0ad1eae")
                            + "<li class='ant-pagination-next ant-pagination-disabled' aria-disabled='true'></li>");
        }, message -> fail(message));

        var vacancies = source.search(site(4), "Java + Kotlin", "JobWatcher/Test");

        assertEquals(List.of(ID, OTHER_ID), vacancies.stream().map(Vacancy::externalId).toList());
        assertEquals(List.of(URI.create(BASE + "/jobs?salary_stated=true&search=Java%20%2B%20Kotlin"),
                URI.create(BASE + "/jobs?salary_stated=true&search=Java%20%2B%20Kotlin&page=2")), requests);
    }

    @Test
    void acceptsCardWithoutUuidAndNeverUsesEstimatedSalary() {
        String estimated = card(ID, "/jobs/java-948123ed4a1b").replace("id=\"feed-job-" + ID + "\"", "")
                .replace("__salary\">150&nbsp;000 ₽", "__salary\">≈ 150&nbsp;000 ₽");
        var fallback = WorkaemSource.parseHtml(estimated, BASE, "Java").getFirst();
        assertEquals("948123ed4a1b", fallback.externalId());
        assertEquals("Example Tech", fallback.company());
        assertEquals("Москва", fallback.city());
        assertEquals("", fallback.salary());

        String withNote = estimated.replace("≈ 150&nbsp;000 ₽", "150&nbsp;000 ₽<span class='job__salaryEstimateNote'>оценка</span>");
        assertEquals("", WorkaemSource.parseHtml(withNote, BASE, "Java").getFirst().salary());
    }

    @Test
    void stopsOnRepeatedPage() throws Exception {
        List<URI> requests = new ArrayList<>();
        var source = new WorkaemSource((uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, card(ID, "/jobs/java-948123ed4a1b") + NEXT);
        }, message -> fail(message));

        assertEquals(1, source.search(site(4), "Java", "JobWatcher/Test").size());
        assertEquals(2, requests.size());
    }

    @Test
    void recognizesExplicitEmptyResults() throws Exception {
        List<String> log = new ArrayList<>();
        var source = new WorkaemSource((uri, userAgent, accept) -> new SourceSupport.Response(200,
                "<section class='SearchRules-module-scss-module__newHash__emptyPanel'></section>"), log::add);

        assertTrue(source.search(site(4), "Java", "JobWatcher/Test").isEmpty());
        assertEquals(1, log.size());
        assertTrue(log.getFirst().contains("0 вакансий"));
    }

    private static Site site(int maxPages) {
        return new Site("workaem", true, BASE + "/?salary_stated=true&page=17&search=old", null, null, maxPages);
    }

    private static String card(String id, String href) {
        return """
                <div id="feed-job-%s" class="ant-card JobCard-module-scss-module__newHash__card">
                  <div class="JobCard-module-scss-module__newHash__metaFacts">
                    <span class="JobCard-module-scss-module__newHash__companyName">Example Tech</span>
                    <span class="JobCard-module-scss-module__newHash__metaText">Москва</span>
                  </div>
                  <a class="JobCard-module-scss-module__newHash__cardLink" href="%s"><h2>Java-разработчик</h2></a>
                  <div class="JobCard-module-scss-module__newHash__salaryLine">
                    <span class="JobCard-module-scss-module__newHash__salary">150&nbsp;000 ₽</span>
                  </div>
                  <div class="JobCard-module-scss-module__newHash__factsLine">
                    <span class="JobCard-module-scss-module__newHash__fact">Senior</span>
                  </div>
                  <div class="JobCard-module-scss-module__newHash__tagsRow">
                    <span class="Chip-module-scss-module__newHash__chip">Java</span>
                    <span class="Chip-module-scss-module__newHash__chip">Spring</span>
                    <button class="JobCard-module-scss-module__newHash__tagMore">+8</button>
                  </div>
                </div>
                """.formatted(id, href);
    }
}
