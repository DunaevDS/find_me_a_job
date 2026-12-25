package com.jobwatcher.notify;

import com.jobwatcher.model.StoredVacancy;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public interface NotificationChannel {
    String id();

    void send(List<StoredVacancy> items, int batchSize, Map<String, String> labels, Consumer<String> log)
            throws IOException, InterruptedException;
}
