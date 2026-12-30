package com.ia.tft.logs.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ia.tft.logs.persistence.SqliteDatabase;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.*;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
        if (manifest == null) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Manifest is required");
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

                if (currentManifest != null && !"finalization_pending".equals(currentStatus)
                        && mapper.readTree(manifestJson).equals(mapper.readTree(currentManifest))) {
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

    @Post("/{matchId}/reopen")
    public Map<String, Object> reopen(@PathVariable String matchId, @Body Map<String, Object> request)
            throws SQLException {
        if (request == null || !(request.get("reason") instanceof String reason)
                || reason.isBlank() || reason.length() > 256) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "A reason of 1..256 characters is required");
        }
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                String currentStatus;
                String currentManifest;
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT status, manifest_json FROM match_integrity WHERE match_id = ?")) {
                    query.setString(1, matchId);
                    try (ResultSet rs = query.executeQuery()) {
                        if (!rs.next()) throw new HttpStatusException(HttpStatus.NOT_FOUND, "Match not found");
                        currentStatus = rs.getString("status");
                        currentManifest = rs.getString("manifest_json");
                    }
                }
                if ("finalization_pending".equals(currentStatus)) {
                    connection.commit();
                    return Map.of("matchId", matchId, "status", currentStatus, "idempotent", true);
                }
                if ("open".equals(currentStatus)) {
                    throw new HttpStatusException(HttpStatus.CONFLICT, "An open match does not need reopening");
                }
                String now = Instant.now().toString();
                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE match_integrity SET status = 'finalization_pending', updated_at = ?
                        WHERE match_id = ?
                        """)) {
                    update.setString(1, now);
                    update.setString(2, matchId);
                    update.executeUpdate();
                }
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("matchId", matchId);
                result.put("status", "finalization_pending");
                result.put("previousStatus", currentStatus);
                result.put("reason", reason);
                result.put("updatedAt", now);
                result.put("idempotent", false);
                try (PreparedStatement history = connection.prepareStatement("""
                        INSERT INTO match_finalization_history(match_id, action, status, manifest_json, result_json, created_at)
                        VALUES (?, 'reopen', 'finalization_pending', ?, ?, ?)
                        """)) {
                    history.setString(1, matchId);
                    history.setString(2, currentManifest);
                    history.setString(3, mapper.writeValueAsString(result));
                    history.setString(4, now);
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
                throw new IllegalStateException("Could not reopen match finalization", e);
            }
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
        if (!(manifest.get("globalSequence") instanceof Map<?, ?> globalRaw)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "globalSequence must be an object");
        }
        @SuppressWarnings("unchecked") Map<String, Object> expectedGlobal = (Map<String, Object>) globalRaw;
        long expectedGlobalMin = number(expectedGlobal.get("sequenceMin"), "globalSequence.sequenceMin");
        long expectedGlobalMax = number(expectedGlobal.get("sequenceMax"), "globalSequence.sequenceMax");
        long expectedGlobalCount = number(expectedGlobal.get("sequenceCount"), "globalSequence.sequenceCount");
        if (expectedGlobalMin > expectedGlobalMax || (expectedGlobalCount == 0
                && (expectedGlobalMin != 0 || expectedGlobalMax != 0))) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid globalSequence range");
        }

        long actualCount = 0;
        Map<String, Long> actualTypes = new TreeMap<>();
        Map<String, PlayerStats> actualPlayers = new TreeMap<>();
        boolean tooManyPlayers = false;
        boolean tooManyEventTypes = false;
        MessageDigest allDigest = newDigest();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT event_id, event_type, player_id, raw_sha256
                FROM ingested_events WHERE match_id = ? ORDER BY event_id
                """)) {
            query.setQueryTimeout(10);
            query.setString(1, matchId);
            try (ResultSet rs = query.executeQuery()) {
                while (rs.next()) {
                    actualCount++;
                    String id = rs.getString("event_id");
                    String type = rs.getString("event_type");
                    String player = rs.getString("player_id");
                    String digest = rs.getString("raw_sha256");
                    updateDigest(allDigest, id, digest);
                    if (actualTypes.containsKey(type) || actualTypes.size() < 128) {
                        actualTypes.merge(type, 1L, Long::sum);
                    } else {
                        tooManyEventTypes = true;
                    }
                    if (player != null) {
                        PlayerStats stats = actualPlayers.get(player);
                        if (stats == null && actualPlayers.size() < 8) {
                            stats = new PlayerStats();
                            actualPlayers.put(player, stats);
                        } else if (stats == null) {
                            tooManyPlayers = true;
                        }
                        if (stats != null) {
                            stats.eventCount++;
                            updateDigest(stats.digest, id, digest);
                        }
                    }
                }
            }
        }
        String actualHash = HexFormat.of().formatHex(allDigest.digest());

        long globalSequenceCount = 0;
        long globalSequenceMin = 0;
        long globalSequenceMax = 0;
        long gapCount = 0;
        long duplicateSequenceCount = 0;
        List<String> gaps = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT global_sequence FROM ingested_events
                WHERE match_id = ? AND global_sequence IS NOT NULL
                ORDER BY global_sequence, event_id
                """)) {
            query.setQueryTimeout(10);
            query.setString(1, matchId);
            try (ResultSet rs = query.executeQuery()) {
                long previous = Long.MIN_VALUE;
                while (rs.next()) {
                    long current = rs.getLong(1);
                    globalSequenceCount++;
                    if (globalSequenceCount == 1) globalSequenceMin = current;
                    globalSequenceMax = current;
                    if (globalSequenceCount > 1) {
                        if (current == previous) duplicateSequenceCount++;
                        else if (current > previous + 1) {
                            gapCount++;
                            addGap(gaps, "global", previous + 1, current - 1);
                        }
                    }
                    previous = current;
                }
            }
        }

        try (PreparedStatement query = connection.prepareStatement("""
                SELECT player_id, player_sequence FROM ingested_events
                WHERE match_id = ? AND player_id IS NOT NULL AND player_sequence IS NOT NULL
                ORDER BY player_id, player_sequence, event_id
                """)) {
            query.setQueryTimeout(10);
            query.setString(1, matchId);
            String previousPlayer = null;
            long previous = Long.MIN_VALUE;
            try (ResultSet rs = query.executeQuery()) {
                while (rs.next()) {
                    String playerId = rs.getString("player_id");
                    long current = rs.getLong("player_sequence");
                    PlayerStats stats = actualPlayers.get(playerId);
                    if (stats == null) continue;
                    stats.sequenceCount++;
                    if (!playerId.equals(previousPlayer)) {
                        stats.sequenceMin = current;
                        previousPlayer = playerId;
                        previous = Long.MIN_VALUE;
                    }
                    stats.sequenceMax = current;
                    if (previous != Long.MIN_VALUE) {
                        if (current == previous) duplicateSequenceCount++;
                        else if (current > previous + 1) {
                            gapCount++;
                            addGap(gaps, "player:" + playerId, previous + 1, current - 1);
                        }
                    }
                    previous = current;
                }
            }
        }

        List<String> mismatches = new ArrayList<>();
        if (expectedCount != actualCount) mismatches.add("event_count");
        if (!expectedTypes.equals(actualTypes) || tooManyEventTypes) mismatches.add("event_types");
        if (tooManyPlayers) mismatches.add("player_limit_exceeded");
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
            if (number(expected.get("eventCount"), "players.eventCount") != actual.eventCount) {
                mismatches.add("player_event_count:" + playerId);
            }
            if (!hash(expected.get("eventsSha256"), "players.eventsSha256")
                    .equals(HexFormat.of().formatHex(actual.digest.digest()))) {
                hashConflict = true;
                mismatches.add("player_hash:" + playerId);
            }
            long min = number(expected.get("sequenceMin"), "players.sequenceMin");
            long max = number(expected.get("sequenceMax"), "players.sequenceMax");
            long sequenceCount = number(expected.get("sequenceCount"), "players.sequenceCount");
            if (min > max || sequenceCount != actual.sequenceCount
                    || (sequenceCount == 0 && (min != 0 || max != 0))
                    || (sequenceCount > 0 && (min != actual.sequenceMin || max != actual.sequenceMax))) {
                mismatches.add("player_sequence_range:" + playerId);
            }
        }
        for (String actualPlayer : actualPlayers.keySet()) {
            if (!expectedPlayers.containsKey(actualPlayer)) mismatches.add("unexpected_player:" + actualPlayer);
        }
        if (expectedGlobalMin != globalSequenceMin || expectedGlobalMax != globalSequenceMax
                || expectedGlobalCount != globalSequenceCount) {
            mismatches.add("global_sequence_range");
        }
        if (gapCount > 0) mismatches.add("sequence_gaps");
        if (duplicateSequenceCount > 0) mismatches.add("duplicate_sequences");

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
        result.put("sequenceGapCount", gapCount);
        result.put("sequenceGaps", gaps);
        result.put("sequenceGapsTruncated", gapCount > gaps.size());
        result.put("duplicateSequenceCount", duplicateSequenceCount);
        return result;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void updateDigest(MessageDigest digest, String eventId, String rawHash) {
        digest.update(eventId.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) ':');
        digest.update(rawHash.getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) '\n');
    }

    private static void addGap(List<String> gaps, String scope, long start, long end) {
        if (gaps.size() < 100) gaps.add(scope + ":" + start + "-" + end);
    }

    private static Map<String, Long> counts(Object value, String field) {
        if (!(value instanceof Map<?, ?> map)) throw new HttpStatusException(HttpStatus.BAD_REQUEST, field + " must be an object");
        if (map.size() > 128) throw new HttpStatusException(HttpStatus.BAD_REQUEST, field + " exceeds 128 event types");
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
            number(player.get("sequenceCount"), "players.sequenceCount");
            hash(player.get("eventsSha256"), "players.eventsSha256");
            if (result.put(id, player) != null) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Duplicate playerId");
        }
        return result;
    }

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
        long eventCount;
        long sequenceCount;
        long sequenceMin;
        long sequenceMax;
        final MessageDigest digest = newDigest();
    }

}
