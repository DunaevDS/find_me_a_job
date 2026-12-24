package com.jobwatcher.source;

import com.jobwatcher.config.AppConfig.Site;
import com.jobwatcher.model.Vacancy;

import java.io.IOException;
import java.util.List;

public interface VacancySource {
    List<Vacancy> search(Site site, String query, String userAgent) throws IOException, InterruptedException;
}
