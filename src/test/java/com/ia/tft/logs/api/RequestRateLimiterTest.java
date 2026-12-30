package com.ia.tft.logs.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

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
}
