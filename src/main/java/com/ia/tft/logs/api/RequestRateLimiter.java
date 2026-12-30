package com.ia.tft.logs.api;

import jakarta.inject.Singleton;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Singleton
public class RequestRateLimiter {
    private static final int MAX_TRACKED_KEYS = 256;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public boolean allow(String key, int limitPerMinute) {
        long now = System.currentTimeMillis();
        Window window = windows.get(key);
        if (window == null) {
            if (windows.size() >= MAX_TRACKED_KEYS) return false;
            Window candidate = new Window(now);
            Window existing = windows.putIfAbsent(key, candidate);
            window = existing == null ? candidate : existing;
        }
        synchronized (window) {
            if (now - window.startedAt >= 60_000L || now < window.startedAt) {
                window.startedAt = now;
                window.requests = 0;
            }
            if (window.requests >= limitPerMinute) return false;
            window.requests++;
            return true;
        }
    }

    int trackedKeys() {
        return windows.size();
    }

    private static final class Window {
        private long startedAt;
        private int requests;
        private Window(long startedAt) { this.startedAt = startedAt; }
    }
}
