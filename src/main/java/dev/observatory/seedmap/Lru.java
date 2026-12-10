package dev.observatory.seedmap;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** A small thread-safe least-recently-used map with a fixed entry limit. */
final class Lru<K, V> {
    private final LinkedHashMap<K, V> entries;

    Lru(int limit) {
        if (limit < 1) throw new IllegalArgumentException("limit");
        entries = new LinkedHashMap<>(Math.min(limit, 1024), .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<K, V> eldest) { return size() > limit; }
        };
    }

    synchronized V get(K key) { return entries.get(key); }

    synchronized void put(K key, V value) { entries.put(key, value); }

    synchronized V computeIfAbsent(K key, Function<K, V> create) { return entries.computeIfAbsent(key, create); }

    synchronized int size() { return entries.size(); }

    /** A copy of the values, oldest access first, without changing their order. */
    synchronized java.util.List<V> values() { return java.util.List.copyOf(entries.values()); }

    synchronized void clear() { entries.clear(); }
}
