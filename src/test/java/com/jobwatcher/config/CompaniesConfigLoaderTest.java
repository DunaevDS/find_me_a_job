package com.jobwatcher.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompaniesConfigLoaderTest {
    @TempDir
    Path tempDir;

    @Test
    void resolvesDefaultAndOverrideRelativeToMainConfigWithoutSiteUrl() throws IOException {
        Path config = write("config.yaml", "sites: [{type: Companies}]\n");
        var site = ConfigLoader.load(config).sites().getFirst();
        assertEquals("companies", site.type());
        assertTrue(site.enabled());
        assertNull(site.url());
        assertEquals(tempDir.resolve("companies.yaml"), site.companiesFile());

        write("config.local.yaml", "sites: [{type: companies, companiesFile: './settings/catalog.yml'}]\n");
        assertEquals(tempDir.resolve("settings/catalog.yml"), ConfigLoader.load(config).sites().getFirst().companiesFile());

        write("config.local.yaml", "sites: [{type: companies, url: 'file:///path'}]\n");
        assertThrows(IOException.class, () -> ConfigLoader.load(config));
        write("config.local.yaml", "sites: [{type: hh}]\n");
        assertThrows(IOException.class, () -> ConfigLoader.load(config));
    }

    @Test
    void copiesOptionalDefaultCatalogOnlyWhenGeneratingNewYamlWithoutReplacingExistingCatalog() throws IOException {
        Path config = tempDir.resolve("config.yaml");
        Path catalog = tempDir.resolve("companies.yaml");
        assertThrows(IOException.class, () -> ConfigLoader.load(config));
        assertTrue(Files.isRegularFile(config));
        try (var resource = ConfigLoader.class.getResourceAsStream("/default-companies.yaml")) {
            assertEquals(resource != null, Files.isRegularFile(catalog));
        }

        Files.delete(config);
        write("companies.yaml", "companies: []\n");
        assertThrows(IOException.class, () -> ConfigLoader.load(config));
        assertEquals("companies: []\n", Files.readString(catalog));

        Files.delete(catalog);
        write("config.yaml", "sites: [{type: companies}]\n");
        Path configuredPath = ConfigLoader.load(config).sites().getFirst().companiesFile();
        assertThrows(IOException.class, () -> CompaniesConfigLoader.load(configuredPath));
        assertFalse(Files.exists(catalog));
    }

    @Test
    void returnsImmutableEntriesIncludingDisabledAndUnknownTemplates() throws IOException {
        Path file = write("companies.yaml", """
                companies:
                  - {id: first, name: First, sector: mid, template: external, url: 'https://example.test/', maxPages: 4}
                  - {id: second, name: Second, enabled: false, note: 'Not ready'}
                """);
        var entries = CompaniesConfigLoader.load(file);
        assertEquals(new CompaniesConfigLoader.Company("first", "First", "mid", true, "external",
                "https://example.test/", 4, null), entries.getFirst());
        assertFalse(entries.getLast().enabled());
        assertNull(entries.getLast().template());
        assertNull(entries.getLast().maxPages());
        assertEquals("Not ready", entries.getLast().note());
        assertThrows(UnsupportedOperationException.class, entries::clear);
    }

    @Test
    void cachesByNormalizedPathAndReloadsOnMtimeChangeOrAfterFailure() throws IOException {
        Path file = write("companies.yaml", "companies: [{id: first, enabled: false}]\n");
        var initial = CompaniesConfigLoader.load(file);
        assertSame(initial, CompaniesConfigLoader.load(tempDir.resolve(".").resolve("companies.yaml")));
        assertTrue(CompaniesConfigLoader.load(write("other.yaml", "companies: []\n")).isEmpty());

        write("companies.yaml", "companies: [{id: other, enabled: false}]\n");
        Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2025-01-01T00:00:00Z")));
        assertEquals("other", CompaniesConfigLoader.load(file).getFirst().id());

        Files.delete(file);
        assertThrows(IOException.class, () -> CompaniesConfigLoader.load(file));
        assertTrue(CompaniesConfigLoader.load(write("companies.yaml", "companies: []\n")).isEmpty());
        assertThrows(IOException.class, () -> CompaniesConfigLoader.load(tempDir));
    }

    @Test
    void rejectsMalformedCompaniesAndUnsafeYaml() throws IOException {
        for (String yaml : List.of(
                "companies: {}", "companies: [null]",
                "companies: [{id: x, enabled: false}, {id: x, enabled: false}]",
                "companies: [{id: x, enabled: 'false'}]",
                "companies: [{id: x, name: X, template: external}]",
                "companies: [{id: x, name: X, template: external, url: 'file:///secret'}]",
                "companies: [{id: x, enabled: false, maxPages: 51}]",
                "companies: [{id: x, id: y, enabled: false}]",
                "companies: [{id: !tag x, enabled: false}]",
                "companies: [&company {id: x, enabled: false}, *company]",
                "companies: []\n---\ncompanies: []")) {
            Path file = write("companies.yaml", yaml);
            assertThrows(IOException.class, () -> CompaniesConfigLoader.load(file), yaml);
        }
    }

    private Path write(String name, String content) throws IOException {
        return Files.writeString(tempDir.resolve(name), content);
    }
}
