package com.jobwatcher.model;

import java.time.Instant;
import java.util.Set;

public record StoredVacancy(Vacancy vacancy, Instant firstSeenAt, Instant lastSeenAt, boolean isNew,
                            Set<String> notifiedChannels) {
    public StoredVacancy {
        notifiedChannels = Set.copyOf(notifiedChannels);
    }

    public StoredVacancy(Vacancy vacancy, Instant firstSeenAt, Instant lastSeenAt, boolean isNew) {
        this(vacancy, firstSeenAt, lastSeenAt, isNew, Set.of());
    }
}
