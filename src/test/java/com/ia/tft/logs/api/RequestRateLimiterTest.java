package com.ia.tft.logs.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import java.util.stream.IntStream;

class RequestRateLimiterTest {
    @Test
    void enforcesPerKeyWindowAndKeepsKeyStorageBounded() {
        RequestRateLimiter limiter = new RequestRateLimiter();
        assertTrue(limiter.allow("token-a", 2));
        assertTrue(limiter.allow("token-a", 2));
        assertFalse(limiter.allow("token-a", 2));
        assertTrue(limiter.allow("token-b", 1));
        assertEquals(2, limiter.trackedKeys());
    }

    @Test
    void rejectsNewPrincipalsAfterBoundedCapacity() {
        RequestRateLimiter limiter = new RequestRateLimiter();
        for (int i = 0; i < 256; i++) assertTrue(limiter.allow("principal-" + i, 1));
        assertFalse(limiter.allow("principal-overflow", 1));
        assertEquals(256, limiter.trackedKeys());
    }
    @Test
    void concurrentBurstCannotGrowTheTrackingMapWithoutBound() {
        RequestRateLimiter limiter = new RequestRateLimiter();
        IntStream.range(0, 10_000).parallel().forEach(i -> limiter.allow("burst-" + i, 1));
        assertTrue(limiter.trackedKeys() <= 256);
    }
}
