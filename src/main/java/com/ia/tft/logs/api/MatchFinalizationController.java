package com.ia.tft.logs.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ia.tft.logs.persistence.SqliteDatabase;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.*;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Instant;
import java.util.*;

@Controller("/v1/ingest/matches")
@ExecuteOn("bounded-db")
public class MatchFinalizationController {
    private static final int MAX_MANIFEST_BYTES = 256 * 1024;
    private final SqliteDatabase database;
    private final ObjectMapper mapper;

    public MatchFinalizationController(SqliteDatabase database, ObjectMapper mapper) {
        this.database = database;
        this.mapper = mapper;
    }

    @Post("/{matchId}/finalize")
    public Map<String, Object> finalizeMatch(@PathVariable String matchId, @Body Map<String, Object> manifest)
            throws SQLException {
        if (matchId == null || matchId.isBlank() || matchId.length() > 128) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid matchId");
        }
        final String manifestJson;
        try {
            manifestJson = mapper.writeValueAsString(manifest);
        } catch (Exception e) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid manifest");
        }
        if (manifestJson.getBytes(StandardCharsets.UTF_8).length > MAX_MANIFEST_BYTES) {
            throw new HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "Manifest exceeds 256 KiB");
        }

        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                if (!matchExists(connection, matchId)) {
                    throw new HttpStatusException(HttpStatus.NOT_FOUND, "Match not found");
                }
                String currentStatus;
                String currentManifest;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT status, manifest_json FROM match_integrity WHERE match_id = ?")) {
                    query.setString(1, matchId);
                    try (ResultSet rs = query.executeQuery()) {
                        if (!rs.next()) throw new HttpStatusException(HttpStatus.NOT_FOUND, "Integrity state not found");
                        currentStatus = rs.getString("status");
                        currentManifest = rs.getString("manifest_json");
                    }
                }

                if ("complete".equals(currentStatus) && manifestJson.equals(currentManifest)) {
                    Map<String, Object> prior = latestResult(connection, matchId);
                    connection.commit();
                    prior.put("idempotent", true);
                    return prior;
                }
                if ("complete".equals(currentStatus) && currentManifest != null) {
                    throw new HttpStatusException(HttpStatus.CONFLICT,
                            "A completed match cannot be finalized with a different manifest; late events must be ingested first");
                }

                Map<String, Object> result = verify(connection, matchId, manifest);
                String status = (String) result.get("status");
                String now = Instant.now().toString();
                result.put("matchId", matchId);
                result.put("updatedAt", now);
                result.put("idempotent", false);

                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE match_integrity SET status = ?, manifest_json = ?, updated_at = ?
                        WHERE match_id = ?
                        """)) {
                    update.setString(1, status);
                    update.setString(2, manifestJson);
                    update.setString(3, now);
                    update.setString(4, matchId);
                    update.executeUpdate();
                }
                try (PreparedStatement history = connection.prepareStatement("""
                        INSERT INTO match_finalization_history(match_id, action, status, manifest_json, result_json, created_at)
                        VALUES (?, 'finalization', ?, ?, ?, ?)
                        """)) {
                    history.setString(1, matchId);
                    history.setString(2, status);
                    history.setString(3, manifestJson);
                    history.setString(4, mapper.writeValueAsString(result));
                    history.setString(5, now);
                    history.executeUpdate();
                }
                connection.commit();
                return result;
            } catch (HttpStatusException e) {
                connection.rollback();
                throw e;
            } catch (Exception e) {
                connection.rollback();
                if (e instanceof SQLException sql) throw sql;
                throw new IllegalStateException("Could not finalize match", e);
            }
        }
    }

    @Get("/{matchId}/finalization-history")
    public HistoryPage history(@PathVariable String matchId,
            @QueryValue(defaultValue = "50") int limit,
            @QueryValue(defaultValue = "") String cursor) throws SQLException {
        if (limit < 1 || limit > 100) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "limit must be 1..100");
        long before = Long.MAX_VALUE;
        if (cursor != null && !cursor.isBlank()) {
            try { before = Long.parseLong(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)); }
            catch (RuntimeException e) { throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor"); }
            if (before < 1) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
        }
        try (Connection connection = database.openConnection();
             PreparedStatement query = connection.prepareStatement("""
                     SELECT history_id, action, status, result_json, created_at
                     FROM match_finalization_history
                     WHERE match_id = ? AND history_id < ?
                     ORDER BY history_id DESC LIMIT ?
                     """)) {
            query.setQueryTimeout(10);
            query.setString(1, matchId);
            query.setLong(2, before);
            query.setInt(3, limit + 1);
            List<Map<String, Object>> items = new ArrayList<>();
            try (ResultSet rs = query.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("historyId", rs.getLong("history_id"));
                    item.put("action", rs.getString("action"));
                    item.put("status", rs.getString("status"));
                    item.put("result", mapper.readValue(rs.getString("result_json"), Map.class));
                    item.put("createdAt", rs.getString("created_at"));
                    items.add(item);
                }
            } catch (Exception e) {
                if (e instanceof SQLException sql) throw sql;
                throw new IllegalStateException("Could not read finalization history", e);
            }
            boolean more = items.size() > limit;
            if (more) items.remove(items.size() - 1);
            String next = more && !items.isEmpty()
                    ? Base64.getUrlEncoder().withoutPadding().encodeToString(
                            String.valueOf(items.get(items.size() - 1).get("historyId")).getBytes(StandardCharsets.UTF_8))
                    : null;
            return new HistoryPage(items, next);
        }
    }

    private Map<String, Object> verify(Connection connection, String matchId, Map<String, Object> manifest)
            throws Exception {
        if (!"1.0".equals(manifest.get("version"))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "manifest.version must be 1.0");
        }
        long expectedCount = number(manifest.get("eventCount"), "eventCount");
        String expectedHash = hash(manifest.get("eventsSha256"), "eventsSha256");
        Map<String, Long> expectedTypes = counts(manifest.get("eventTypes"), "eventTypes");
        Map<String, Map<String, Object>> expectedPlayers = players(manifest.get("players"));

        long actualCount = 0;
        String actualHash;
        Map<String, Long> actualTypes = new TreeMap<>();
        Map<String, PlayerStats> actualPlayers = new TreeMap<>();
        List<Long> globalSequences = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT event_id, event_type, player_id, global_sequence, player_sequence, raw_sha256
                FROM ingested_events WHERE match_id = ? ORDER BY event_id
                """)) {
            query.setQueryTimeout(10);
            query.setString(1, matchId);
            StringBuilder all = new StringBuilder();
            try (ResultSet rs = query.executeQuery()) {
                while (rs.next()) {
                    actualCount++;
                    String id = rs.getString("event_id");
                    String type = rs.getString("event_type");
                    String player = rs.getString("player_id");
                    String digest = rs.getString("raw_sha256");
                    all.append(id).append(':').append(digest).append('\\n');
                    actualTypes.merge(type, 1L, Long::sum);
                    if (player != null) {
                        PlayerStats stats = actualPlayers.computeIfAbsent(player, ignored -> new PlayerStats());
                        stats.count++;
                        stats.hashInput.append(id).append(':').append(digest).append('\\n');
                        long seq = rs.getLong("player_sequence");
                        if (!rs.wasNull()) stats.sequences.add(seq);
                    }
                    long global = rs.getLong("global_sequence");
                    if (!rs.wasNull()) globalSequences.add(global);
                }
            }
            actualHash = sha256(all.toString());
        }

        List<String> mismatches = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        if (expectedCount != actualCount) mismatches.add("event_count");
        if (!expectedTypes.equals(actualTypes)) mismatches.add("event_types");
        boolean hashConflict = !expectedHash.equals(actualHash);
        if (hashConflict) mismatches.add("events_sha256");

        for (Map.Entry<String, Map<String, Object>> entry : expectedPlayers.entrySet()) {
            String playerId = entry.getKey();
            Map<String, Object> expected = entry.getValue();
            PlayerStats actual = actualPlayers.get(playerId);
            if (actual == null) {
                mismatches.add("missing_player:" + playerId);
                continue;
            }
            if (number(expected.get("eventCount"), "players.eventCount") != actual.count) {
                mismatches.add("player_event_count:" + playerId);
            }
            if (!hash(expected.get("eventsSha256"), "players.eventsSha256").equals(sha256(actual.hashInput.toString()))) {
                hashConflict = true;
                mismatches.add("player_hash:" + playerId);
            }
            long min = number(expected.get("sequenceMin"), "players.sequenceMin");
            long max = number(expected.get("sequenceMax"), "players.sequenceMax");
            List<Long> sequences = actual.sequences.stream().distinct().sorted().toList();
            if (sequences.isEmpty() || sequences.get(0) != min || sequences.get(sequences.size() - 1) != max) {
                mismatches.add("player_sequence_range:" + playerId);
            }
            addGaps(gaps, "player:" + playerId, sequences);
        }
        for (String actualPlayer : actualPlayers.keySet()) {
            if (!expectedPlayers.containsKey(actualPlayer)) mismatches.add("unexpected_player:" + actualPlayer);
        }
        addGaps(gaps, "global", globalSequences.stream().distinct().sorted().toList());
        if (!gaps.isEmpty()) mismatches.add("sequence_gaps");

        String status = hashConflict ? "conflict" : (mismatches.isEmpty() ? "complete" : "incomplete");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("expectedEventCount", expectedCount);
        result.put("actualEventCount", actualCount);
        result.put("expectedEventsSha256", expectedHash);
        result.put("actualEventsSha256", actualHash);
        result.put("actualEventTypes", actualTypes);
        result.put("playersChecked", expectedPlayers.size());
        result.put("mismatches", mismatches);
        result.put("sequenceGaps", gaps);
        return result;
    }

    private static void addGaps(List<String> gaps, String scope, List<Long> values) {
        for (int i = 1; i < values.size(); i++) {
            long previous = values.get(i - 1), current = values.get(i);
            if (current > previous + 1) gaps.add(scope + ":" + (previous + 1) + "-" + (current - 1));
        }
    }

    private static Map<String, Long> counts(Object value, String field) {
        if (!(value instanceof Map<?, ?> map)) throw new HttpStatusException(HttpStatus.BAD_REQUEST, field + " must be an object");
        Map<String, Long> result = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank()) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid " + field);
            result.put(key, number(entry.getValue(), field));
        }
        return result;
    }

    private static Map<String, Map<String, Object>> players(Object value) {
        if (!(value instanceof List<?> list) || list.size() > 8) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "players must be an array with at most 8 entries");
        }
        Map<String, Map<String, Object>> result = new TreeMap<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> raw) || !(raw.get("playerId") instanceof String id) || id.isBlank()) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid players entry");
            }
            @SuppressWarnings("unchecked") Map<String, Object> player = (Map<String, Object>) raw;
            number(player.get("eventCount"), "players.eventCount");
            number(player.get("sequenceMin"), "players.sequenceMin");
            number(player.get("sequenceMax"), "players.sequenceMax");
            hash(player.get("eventsSha256"), "players.eventsSha256");
            if (result.put(id, player) != null) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Duplicate playerId");
        }
        return result;
    }

    private static Map<String, Long> counts(Object value, String field, boolean ignored) { return counts(value, field); }
    private static long number(Object value, String field) {
        if (!(value instanceof Number number) || number.doubleValue() != number.longValue() || number.longValue() < 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, field + " must be a non-negative integer");
        }
        return number.longValue();
    }
    private static String hash(Object value, String field) {
        if (!(value instanceof String text) || !text.matches("(?i)[0-9a-f]{64}")) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, field + " must be a SHA-256 hex digest");
        }
        return text.toLowerCase(Locale.ROOT);
    }
    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    private static boolean matchExists(Connection connection, String matchId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM matches WHERE match_id = ?")) {
            query.setString(1, matchId);
            try (ResultSet rs = query.executeQuery()) { return rs.next(); }
        }
    }
    private Map<String, Object> latestResult(Connection connection, String matchId) throws Exception {
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT result_json FROM match_finalization_history
                WHERE match_id = ? AND action = 'finalization'
                ORDER BY history_id DESC LIMIT 1
                """)) {
            query.setString(1, matchId);
            try (ResultSet rs = query.executeQuery()) {
                if (rs.next()) return mapper.readValue(rs.getString(1), Map.class);
            }
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("matchId", matchId);
        fallback.put("status", "complete");
        fallback.put("idempotent", true);
        return fallback;
    }
    private static final class PlayerStats {
        long count;
        final StringBuilder hashInput = new StringBuilder();
        final List<Long> sequences = new ArrayList<>();
    }

    @Serdeable
    public record HistoryPage(List<Map<String, Object>> items, String nextCursor) {}
}
