package com.jobwatcher.model;

import java.time.Instant;

public record Vacancy(String source, String externalId, String title, String company, String salary, String city,
                      Instant publishedAt, String url, String query, String level, String skills, String category) {
    public Vacancy(String source, String externalId, String title, String company, String salary, String city,
                   Instant publishedAt, String url, String query, String level, String skills) {
        this(source, externalId, title, company, salary, city, publishedAt, url, query, level, skills, null);
    }

    public Vacancy withCategory(String category) {
        return new Vacancy(source, externalId, title, company, salary, city, publishedAt, url, query, level, skills,
                category);
    }

    public String key() {
        return source + ":" + externalId;
    }
}
