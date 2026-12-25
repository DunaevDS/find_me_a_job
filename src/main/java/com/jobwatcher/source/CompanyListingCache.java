package com.jobwatcher.source;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.LongSupplier;

final class CompanyListingCache<K, V> {
    private final Map<K, Entry<V>> entries = new HashMap<>();
    private final LongSupplier time;
    private final long ttlNanos;

    CompanyListingCache(Duration ttl, LongSupplier time) {
        this.ttlNanos = ttl.toNanos();
        this.time = time;
    }

    V get(K key, Loader<V> loader) throws IOException, InterruptedException {
        for (;;) {
            Entry<V> entry;
            boolean owner;
            synchronized (entries) {
                long now = time.getAsLong();
                entries.values().removeIf(value -> value.result.isDone() && now - value.completedAt >= ttlNanos);
                entry = entries.get(key);
                owner = entry == null;
                if (owner) {
                    entry = new Entry<>();
                    entries.put(key, entry);
                }
            }
            if (owner) return load(key, entry, loader);
            try {
                return entry.result.get();
            } catch (ExecutionException ex) {
                // Прерывание владельца не отменяет независимые запросы, ожидающие эту выдачу.
                if (ex.getCause() instanceof InterruptedException) continue;
                if (ex.getCause() instanceof IOException io) throw io;
                if (ex.getCause() instanceof RuntimeException runtime) throw runtime;
                if (ex.getCause() instanceof Error error) throw error;
                throw new IOException(ex.getCause());
            }
        }
    }

    private V load(K key, Entry<V> entry, Loader<V> loader) throws IOException, InterruptedException {
        try {
            V value = loader.load();
            entry.completedAt = time.getAsLong();
            entry.result.complete(value);
            return value;
        } catch (IOException | InterruptedException | RuntimeException | Error ex) {
            synchronized (entries) {
                entries.remove(key, entry);
                entry.result.completeExceptionally(ex);
            }
            throw ex;
        }
    }

    @FunctionalInterface
    interface Loader<V> {
        V load() throws IOException, InterruptedException;
    }

    private static final class Entry<V> {
        private final CompletableFuture<V> result = new CompletableFuture<>();
        private long completedAt;
    }
}
