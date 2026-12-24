package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceTemplateTest {
    @TempDir Path overrides;

    @Test
    void mergesJsonOverridesAndKeepsBuiltinUnchanged() throws IOException {
        var builtin = SourceTemplate.builtin("habr");
        assertSame(builtin, SourceTemplate.load("habr", overrides));
        Files.writeString(overrides.resolve("habr.json"), """
                {"listing":{"path":"/jobs"},"fields":{"company":[{"selector":"span","attribute":"title"},"strong"]}}
                """);
        var template = SourceTemplate.load("HABR", overrides);
        assertEquals("/jobs", template.value("listing.path"));
        assertEquals("q", template.value("listing.queryParameter"));
        assertEquals(List.of("habr.com"), template.values("allowedHosts"));
        assertEquals("/vacancies", builtin.value("listing.path"));
        var card = Jsoup.parse("<div><span title='  Acme Ltd  '>wrong</span><strong>Fallback</strong></div>").selectFirst("div");
        assertEquals("Acme Ltd", template.field(card, "company"));
        card.selectFirst("span").removeAttr("title");
        assertEquals("Fallback", template.field(card, "company"));
        assertEquals("", template.field(card, "missing"));
    }

    @Test
    void rejectsMalformedOverridesAndInvalidRequiredValues() throws IOException {
        Path file = overrides.resolve("habr.json");
        for (String invalid : List.of("[]", "{} {}", "{\"cardSelector\":\"[\"}", "{\"cardSelector\":null}",
                "{\"allowedHosts\":[]}", "{\"allowedHosts\":[\"https://habr.com\"]}",
                "{\"vacancyPathRegex\":\"/no-id\"}")) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> SourceTemplate.load("habr", overrides), invalid);
        }
        assertThrows(IOException.class, () -> SourceTemplate.load("../habr", overrides));
    }

    @Test
    void wildcardMatchesOnlySubdomainsAndCanonicalizesLinks() throws IOException {
        Files.writeString(overrides.resolve("habr.json"), """
                {"allowedHosts":["*.example.org"],"vacancyPathRegex":"/jobs/([0-9]+)/?"}
                """);
        var template = SourceTemplate.load("habr", overrides);
        String base = "https://jobs.example.org/jobs";
        assertEquals(new SourceSupport.Link("12", "https://jobs.example.org/jobs/12"),
                template.vacancyLink(base, "/jobs/12/?utm=ignored#fragment"));
        assertNull(template.vacancyLink(base, "https://example.org/jobs/12"));
        assertNull(template.vacancyLink(base, "https://jobs.example.org.evil.test/jobs/12"));
    }

    @Test
    void appliesOverridesToSearchButNotPublicParser() throws Exception {
        Files.writeString(overrides.resolve("habr.json"), """
                {
                  "listing":{"path":"/jobs","queryParameter":"term","firstPage":0},
                  "search":{"maxPagesDefault":1},
                  "cardSelector":"article", "anchorSelector":"a",
                  "allowedHosts":["example.org"], "vacancyPathRegex":"/jobs/([0-9]+)"
                }
                """);
        String html = "<article><a href='/jobs/42'>Java Engineer</a></article>";
        List<URI> requests = new ArrayList<>();
        var source = new HabrSource((uri, userAgent, accept) -> {
            requests.add(uri);
            return new SourceSupport.Response(200, html);
        }, ignored -> { });
        var site = new Site("habr", true, "https://jobs.example.org", null, null, 2, null, null, null, overrides, false);

        assertEquals("42", source.search(site, "java kotlin", "test").getFirst().externalId());
        assertEquals(1, requests.size());
        assertEquals("/jobs", requests.getFirst().getPath());
        assertTrue(requests.getFirst().getRawQuery().contains("term=java%20kotlin"));
        assertTrue(requests.getFirst().getRawQuery().contains("page=0"));
        assertTrue(HabrSource.parseHtml(html, "https://jobs.example.org", "java kotlin").isEmpty());
    }
}
