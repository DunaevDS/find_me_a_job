package com.jobwatcher.model;

import java.time.Instant;

public record StoredVacancy(Vacancy vacancy, Instant firstSeenAt, Instant lastSeenAt, boolean isNew) { }
