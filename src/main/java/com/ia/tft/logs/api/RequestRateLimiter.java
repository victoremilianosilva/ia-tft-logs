package com.ia.tft.logs.api;

import jakarta.inject.Singleton;

import java.util.concurrent.ConcurrentHashMap;

@Singleton
public class RequestRateLimiter {
    private static final int MAX_TRACKED_KEYS = 256;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public boolean allow(String key, int limitPerMinute) {
        long now = System.currentTimeMillis();
        Window window = windows.get(key);
        if (window == null) {
            synchronized (windows) {
                window = windows.get(key);
                if (window == null) {
                    if (windows.size() >= MAX_TRACKED_KEYS) evictExpired(now);
                    if (windows.size() >= MAX_TRACKED_KEYS) return false;
                    window = new Window(now);
                    windows.put(key, window);
                }
            }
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

    private void evictExpired(long now) {
        windows.forEach((key, candidate) -> {
            synchronized (candidate) {
                if (now - candidate.startedAt >= 60_000L || now < candidate.startedAt) {
                    windows.remove(key, candidate);
                }
            }
        });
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
