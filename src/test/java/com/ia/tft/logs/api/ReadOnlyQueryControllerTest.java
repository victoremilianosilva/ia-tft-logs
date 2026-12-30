package com.ia.tft.logs.api;

import com.ia.tft.logs.persistence.SqliteEventRepository;
import com.ia.tft.logs.persistence.StoredEvent;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@MicronautTest
class ReadOnlyQueryControllerTest {
    @Inject ReadOnlyQueryController queries;
    @Inject SqliteEventRepository events;

    @Test
    void eventPagesAreStableAndKeepOriginalPayload() throws SQLException {
        String match = UUID.randomUUID().toString();
        StoredEvent first = event(match, "test.page", 1, "{\"raw\":\"first\"}");
        StoredEvent second = event(match, "test.page", 2, "{\"raw\":\"second\"}");
        events.persist(first);
        events.persist(second);

        var page1 = queries.events(match, 1, "", "", "test.page", 0, 0, "", "");
        assertEquals(1, page1.items().size());
        assertNotNull(page1.nextCursor());
        assertTrue(page1.items().get(0).get("rawPayload").toString().contains("\"raw\":\"first\""));

        var page2 = queries.events(match, 1, page1.nextCursor(), "", "test.page", 0, 0, "", "");
        assertEquals(1, page2.items().size());
        assertNull(page2.nextCursor());
        assertNotEquals(page1.items().get(0).get("eventId"), page2.items().get(0).get("eventId"));
    }

    @Test
    void supportsPlayerAndSequenceFilters() throws SQLException {
        String match = UUID.randomUUID().toString();
        events.persist(event(match, "ppo.decision", 4, "{\"active_strategy\":\"roll\"}"));
        var page = queries.decisions(match, 10, "", "player-a", 4, 4, "", "");
        assertEquals(1, page.items().size());
        assertEquals("player-a", page.items().get(0).get("playerId"));
    }

    @Test
    void rejectsInvalidPageSizeAndSequenceRange() {
        String match = UUID.randomUUID().toString();
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(HttpStatusException.class,
                () -> queries.events(match, 101, "", "", "", 0, 0, "", "")).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(HttpStatusException.class,
                () -> queries.events(match, 10, "", "", "", 8, 3, "", "")).getStatus());
    }

    @Test
    void returnsNotFoundForUnknownMatch() throws SQLException {
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(HttpStatusException.class,
                () -> queries.match(UUID.randomUUID().toString())).getStatus());
    }

    @Test
    void largeRawPayloadsAreSplitBeforeTheResponseMemoryBudgetIsExceeded() throws SQLException {
        String match = UUID.randomUUID().toString();
        String largePayload = "{\"blob\":\"" + "x".repeat(200 * 1024) + "\"}";
        events.persist(event(match, "test.large", 1, largePayload));
        events.persist(event(match, "test.large", 2, largePayload));

        var page = queries.events(match, 100, "", "", "test.large", 0, 0, "", "");
        assertEquals(1, page.items().size());
        assertNotNull(page.nextCursor());
    }

    private StoredEvent event(String match, String type, long sequence, String payload) {
        String id = UUID.randomUUID().toString();
        String raw = "{\"schema_version\":\"1.0\",\"event_id\":\"" + id
                + "\",\"event_type\":\"" + type + "\",\"match\":{\"match_id\":\"" + match
                + "\"},\"identity\":{\"player_id\":\"player-a\",\"player_sequence\":" + sequence
                + ",\"decision_sequence\":" + sequence + "},\"payload\":" + payload + "}";
        return new StoredEvent(id, match, "1.0", type, Instant.now().toString(), Instant.now().toString(),
                "test", "1", "session-a", null, null, "player-a", 0, sequence, sequence, sequence,
                "roll", raw);
    }
}
