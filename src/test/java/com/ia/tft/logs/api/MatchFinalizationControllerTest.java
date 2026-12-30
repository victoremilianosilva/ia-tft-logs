package com.ia.tft.logs.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ia.tft.logs.persistence.SqliteDatabase;
import com.ia.tft.logs.persistence.SqliteEventRepository;
import com.ia.tft.logs.persistence.StoredEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MatchFinalizationControllerTest {
    @TempDir Path temporaryDirectory;

    @Test
    void finalizationIsIdempotentAndLateEventsRequireControlledReverification() throws Exception {
        Fixture fixture = new Fixture(temporaryDirectory.resolve("complete.db"));
        fixture.persist("event-1", 1, 1);
        fixture.persist("event-2", 2, 2);

        Map<String, Object> manifest = fixture.manifest(List.of("event-1", "event-2"), 1, 2);
        Map<String, Object> first = fixture.controller.finalizeMatch("match-1", manifest);
        assertEquals("complete", first.get("status"));
        assertEquals(false, first.get("idempotent"));

        Map<String, Object> retry = fixture.controller.finalizeMatch("match-1", manifest);
        assertEquals("complete", retry.get("status"));
        assertEquals(true, retry.get("idempotent"));

        fixture.persist("event-3", 3, 3);
        try (Connection connection = fixture.database.openConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT status FROM match_integrity WHERE match_id = 'match-1'");
             ResultSet rs = query.executeQuery()) {
            assertTrue(rs.next());
            assertEquals("finalization_pending", rs.getString(1));
        }

        Map<String, Object> updated = fixture.manifest(List.of("event-1", "event-2", "event-3"), 1, 3);
        Map<String, Object> finalResult = fixture.controller.finalizeMatch("match-1", updated);
        assertEquals("complete", finalResult.get("status"));

        try (Connection connection = fixture.database.openConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT action, status FROM match_finalization_history WHERE match_id = 'match-1' ORDER BY history_id");
             ResultSet rs = query.executeQuery()) {
            assertTrue(rs.next());
            assertEquals("finalization", rs.getString("action"));
            assertEquals("complete", rs.getString("status"));
            assertTrue(rs.next());
            assertEquals("late_event", rs.getString("action"));
            assertEquals("finalization_pending", rs.getString("status"));
            assertTrue(rs.next());
            assertEquals("finalization", rs.getString("action"));
            assertEquals("complete", rs.getString("status"));
            assertFalse(rs.next());
        }

        MatchIntegrityHistoryController history = new MatchIntegrityHistoryController(fixture.database, new ObjectMapper());
        MatchIntegrityHistoryController.HistoryPage firstPage = history.history("match-1", 1, "");
        assertEquals(1, firstPage.items().size());
        assertNotNull(firstPage.nextCursor());
        MatchIntegrityHistoryController.HistoryPage secondPage =
                history.history("match-1", 1, firstPage.nextCursor());
        assertEquals(1, secondPage.items().size());
    }

    @Test
    void completedMatchCanBeReopenedWithReasonAndReverified() throws Exception {
        Fixture fixture = new Fixture(temporaryDirectory.resolve("reopen.db"));
        fixture.persist("event-1", 1, 1);
        Map<String, Object> original = fixture.manifest(List.of("event-1"), 1, 1);
        assertEquals("complete", fixture.controller.finalizeMatch("match-1", original).get("status"));

        Map<String, Object> reopened = fixture.controller.reopen("match-1", Map.of("reason", "producer reconciliation"));
        assertEquals("finalization_pending", reopened.get("status"));
        assertEquals("complete", reopened.get("previousStatus"));
        assertEquals(false, reopened.get("idempotent"));

        Map<String, Object> retry = fixture.controller.reopen("match-1", Map.of("reason", "retry"));
        assertEquals(true, retry.get("idempotent"));

        Map<String, Object> corrected = fixture.manifest(List.of("event-1"), 1, 1);
        corrected.put("eventCount", 2);
        corrected.put("eventTypes", Map.of("ppo.decision", 2));
        corrected.put("globalSequence", Map.of("sequenceMin", 1, "sequenceMax", 2, "sequenceCount", 2));
        @SuppressWarnings("unchecked")
        Map<String, Object> correctedPlayer = new LinkedHashMap<>(
                (Map<String, Object>) ((List<?>) corrected.get("players")).get(0));
        correctedPlayer.put("eventCount", 2);
        correctedPlayer.put("sequenceMax", 2);
        correctedPlayer.put("sequenceCount", 2);
        corrected.put("players", List.of(correctedPlayer));
        Map<String, Object> result = fixture.controller.finalizeMatch("match-1", corrected);
        assertEquals("incomplete", result.get("status"));
    }

    @Test
    void missingPlayerSequenceIsReportedAsIncomplete() throws Exception {
        Fixture fixture = new Fixture(temporaryDirectory.resolve("gap.db"));
        fixture.persist("event-1", 1, 1);
        fixture.persist("event-3", 3, 3);
        Map<String, Object> result = fixture.controller.finalizeMatch("match-1",
                fixture.manifest(List.of("event-1", "event-3"), 1, 3));
        assertEquals("incomplete", result.get("status"));
        assertTrue(((List<?>) result.get("sequenceGaps")).contains("player:player-1:2-2"));
        assertTrue(((List<?>) result.get("sequenceGaps")).contains("global:2-2"));
    }

    @Test
    void hashMismatchIsClassifiedAsConflict() throws Exception {
        Fixture fixture = new Fixture(temporaryDirectory.resolve("hash.db"));
        fixture.persist("event-1", 1, 1);
        Map<String, Object> manifest = fixture.manifest(List.of("event-1"), 1, 1);
        manifest.put("eventsSha256", "0".repeat(64));
        Map<String, Object> result = fixture.controller.finalizeMatch("match-1", manifest);
        assertEquals("conflict", result.get("status"));
        assertTrue(((List<?>) result.get("mismatches")).contains("events_sha256"));
    }

    private static final class Fixture {
        final SqliteDatabase database;
        final SqliteEventRepository repository;
        final MatchFinalizationController controller;

        Fixture(Path path) throws Exception {
            database = new SqliteDatabase(path.toString());
            database.initialize();
            repository = new SqliteEventRepository(database);
            controller = new MatchFinalizationController(database, new ObjectMapper());
        }

        void persist(String id, long global, long player) throws Exception {
            String raw = "{\"event_id\":\"" + id + "\",\"event_type\":\"ppo.decision\",\"match\":{\"match_id\":\"match-1\"}}";
            repository.persist(new StoredEvent(id, "match-1", "1.0", "ppo.decision", null,
                    "2026-12-30T15:00:00Z", "viewer", "1.0", "session-1", null, null,
                    "player-1", 1, global, player, player, null, raw));
        }

        Map<String, Object> manifest(List<String> ids, long min, long max) throws Exception {
            List<String> sorted = ids.stream().sorted().toList();
            StringBuilder all = new StringBuilder();
            for (String id : sorted) all.append(id).append(':').append(eventHash(id)).append('\n');
            return new LinkedHashMap<>(Map.of(
                    "version", "1.0",
                    "eventCount", ids.size(),
                    "eventsSha256", sha256(all.toString()),
                    "eventTypes", Map.of("ppo.decision", ids.size()),
                    "globalSequence", Map.of("sequenceMin", min, "sequenceMax", max, "sequenceCount", ids.size()),
                    "players", List.of(Map.of("playerId", "player-1", "eventCount", ids.size(),
                            "sequenceMin", min, "sequenceMax", max, "sequenceCount", ids.size(),
                            "eventsSha256", sha256(all.toString())))
            ));
        }

        String eventHash(String id) throws Exception {
            String raw = "{\"event_id\":\"" + id + "\",\"event_type\":\"ppo.decision\",\"match\":{\"match_id\":\"match-1\"}}";
            return sha256(raw);
        }
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
