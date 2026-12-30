package com.ia.tft.logs.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import com.ia.tft.logs.persistence.SqliteDatabase;

import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.Base64;

@Controller("/api/v1")
@ExecuteOn("bounded-db")
public class ReadOnlyQueryController {
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 100;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_PAGE_RAW_BYTES = 300 * 1024;
    private static final int QUERY_TIMEOUT_SECONDS = 10;
    private final SqliteDatabase database;
    private final ObjectMapper mapper;

    public ReadOnlyQueryController(SqliteDatabase database, ObjectMapper mapper) {
        this.database = database;
        this.mapper = mapper;
    }

    @Get("/matches")
    public Page<Map<String, Object>> matches(@QueryValue(defaultValue = "50") int limit,
            @QueryValue(defaultValue = "") String cursor) throws SQLException {
        int size = limit(limit);
        Cursor c = decode(cursor);
        String sql = "SELECT match_id, first_received_at, last_received_at, event_count FROM matches "
                + (c == null ? "" : "WHERE (last_received_at > ? OR (last_received_at = ? AND match_id > ?)) ")
                + "ORDER BY last_received_at, match_id LIMIT ?";
        try (Connection con = database.openConnection(); PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            int i = 1;
            if (c != null) { ps.setString(i++, c.time); ps.setString(i++, c.time); ps.setString(i++, c.id); }
            ps.setInt(i, size + 1);
            List<Map<String, Object>> rows = new ArrayList<>();
            while (rows.size() < size + 1) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.add(Map.of("matchId", rs.getString("match_id"),
                            "firstReceivedAt", rs.getString("first_received_at"),
                            "lastReceivedAt", rs.getString("last_received_at"),
                            "eventCount", rs.getLong("event_count")));
                }
                break;
            }
            boolean more = rows.size() > size;
            if (more) rows.remove(rows.size() - 1);
            String next = more && !rows.isEmpty() ? encode(new Cursor((String) rows.get(rows.size()-1).get("lastReceivedAt"),
                    (String) rows.get(rows.size()-1).get("matchId"))) : null;
            return page(rows, next);
        }
    }

    @Get("/matches/{matchId}")
    public Map<String, Object> match(@PathVariable String matchId) throws SQLException {
        try (Connection con = database.openConnection(); PreparedStatement ps = con.prepareStatement(
                "SELECT match_id, first_received_at, last_received_at, event_count FROM matches WHERE match_id = ?")) {
            ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            ps.setString(1, matchId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw notFound();
                return Map.of("matchId", rs.getString("match_id"), "firstReceivedAt", rs.getString("first_received_at"),
                        "lastReceivedAt", rs.getString("last_received_at"), "eventCount", rs.getLong("event_count"));
            }
        }
    }

    @Get("/matches/{matchId}/events")
    public Page<Map<String, Object>> events(@PathVariable String matchId,
            @QueryValue(defaultValue = "50") int limit, @QueryValue(defaultValue = "") String cursor,
            @QueryValue(defaultValue = "") String playerId, @QueryValue(defaultValue = "") String eventType,
            @QueryValue(defaultValue = "0") long sequenceMin, @QueryValue(defaultValue = "0") long sequenceMax,
            @QueryValue(defaultValue = "") String from, @QueryValue(defaultValue = "") String to) throws SQLException {
        return queryEvents(matchId, limit, cursor, playerId, eventType, sequenceMin, sequenceMax, from, to, null);
    }

    @Get("/matches/{matchId}/decisions")
    public Page<Map<String, Object>> decisions(@PathVariable String matchId,
            @QueryValue(defaultValue = "50") int limit, @QueryValue(defaultValue = "") String cursor,
            @QueryValue(defaultValue = "") String playerId, @QueryValue(defaultValue = "0") long sequenceMin,
            @QueryValue(defaultValue = "0") long sequenceMax, @QueryValue(defaultValue = "") String from,
            @QueryValue(defaultValue = "") String to) throws SQLException {
        return queryEvents(matchId, limit, cursor, playerId, "ppo.decision", sequenceMin, sequenceMax, from, to, "decision_sequence");
    }

    @Get("/matches/{matchId}/players/{playerId}")
    public Page<Map<String, Object>> player(@PathVariable String matchId, @PathVariable String playerId,
            @QueryValue(defaultValue = "50") int limit, @QueryValue(defaultValue = "") String cursor,
            @QueryValue(defaultValue = "") String eventType, @QueryValue(defaultValue = "0") long sequenceMin,
            @QueryValue(defaultValue = "0") long sequenceMax, @QueryValue(defaultValue = "") String from,
            @QueryValue(defaultValue = "") String to) throws SQLException {
        return queryEvents(matchId, limit, cursor, playerId, eventType, sequenceMin, sequenceMax, from, to, "player_sequence");
    }

    @Get("/matches/{matchId}/diagnostics")
    public Page<Map<String, Object>> diagnostics(@PathVariable String matchId,
            @QueryValue(defaultValue = "50") int limit, @QueryValue(defaultValue = "") String cursor,
            @QueryValue(defaultValue = "") String playerId, @QueryValue(defaultValue = "") String from,
            @QueryValue(defaultValue = "") String to) throws SQLException {
        return queryEvents(matchId, limit, cursor, playerId, "diagnostic.recorded", 0, 0, from, to, null);
    }

    @Get("/matches/{matchId}/integrity")
    public Map<String, Object> integrity(@PathVariable String matchId) throws SQLException {
        try (Connection con = database.openConnection(); PreparedStatement ps = con.prepareStatement(
                "SELECT status, manifest_json, updated_at, length(CAST(manifest_json AS BLOB)) AS manifest_length FROM match_integrity WHERE match_id = ?")) {
            ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            ps.setString(1, matchId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw notFound();
                if (rs.getLong("manifest_length") > MAX_RESPONSE_BYTES / 4) {
                    throw new HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "Integrity manifest exceeds response budget");
                }
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("matchId", matchId); result.put("status", rs.getString("status"));
                result.put("manifest", rs.getString("manifest_json")); result.put("updatedAt", rs.getString("updated_at"));
                enforceResponseBudget(result);
                return result;
            }
        }
    }

    private Page<Map<String, Object>> queryEvents(String matchId, int requestedLimit, String cursor,
            String playerId, String eventType, long sequenceMin, long sequenceMax, String from, String to,
            String sequenceColumn) throws SQLException {
        int size = limit(requestedLimit);
        if (sequenceMin < 0 || sequenceMax < 0 || (sequenceMax > 0 && sequenceMax < sequenceMin))
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid sequence range");
        Cursor c = decode(cursor);
        String seq = sequenceColumn == null ? "global_sequence" : sequenceColumn;
        StringBuilder sql = new StringBuilder("SELECT event_id, event_type, occurred_at, received_at, player_id, seat, ")
                .append("global_sequence, player_sequence, decision_sequence, raw_json FROM ingested_events WHERE match_id = ?");
        List<Object> args = new ArrayList<>(); args.add(matchId);
        if (!playerId.isBlank()) { sql.append(" AND player_id = ?"); args.add(playerId); }
        if (!eventType.isBlank()) { sql.append(" AND event_type = ?"); args.add(eventType); }
        if (sequenceMin > 0) { sql.append(" AND ").append(seq).append(" >= ?"); args.add(sequenceMin); }
        if (sequenceMax > 0) { sql.append(" AND ").append(seq).append(" <= ?"); args.add(sequenceMax); }
        if (!from.isBlank()) { sql.append(" AND occurred_at >= ?"); args.add(from); }
        if (!to.isBlank()) { sql.append(" AND occurred_at <= ?"); args.add(to); }
        if (c != null) {
            sql.append(" AND (received_at > ? OR (received_at = ? AND event_id > ?))");
            args.add(c.time); args.add(c.time); args.add(c.id);
        }
        sql.append(" ORDER BY received_at, event_id LIMIT ?");
        args.add(size + 1);
        try (Connection con = database.openConnection(); PreparedStatement ps = con.prepareStatement(sql.toString())) {
            ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            for (int i = 0; i < args.size(); i++) ps.setObject(i + 1, args.get(i));
            List<Map<String, Object>> rows = new ArrayList<>();
            boolean more = false;
            int rawPayloadBytes = 0;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String rawPayload = rs.getString("raw_json");
                    int rowPayloadBytes = rawPayload.getBytes(StandardCharsets.UTF_8).length;
                    if (rows.size() >= size || rawPayloadBytes + rowPayloadBytes > MAX_PAGE_RAW_BYTES) {
                        more = true;
                        break;
                    }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("eventId", rs.getString("event_id")); row.put("eventType", rs.getString("event_type"));
                    row.put("occurredAt", rs.getString("occurred_at")); row.put("receivedAt", rs.getString("received_at"));
                    row.put("playerId", rs.getString("player_id")); row.put("seat", rs.getObject("seat"));
                    row.put("globalSequence", rs.getObject("global_sequence")); row.put("playerSequence", rs.getObject("player_sequence"));
                    row.put("decisionSequence", rs.getObject("decision_sequence")); row.put("rawPayload", rawPayload);
                    rows.add(row);
                    rawPayloadBytes += rowPayloadBytes;
                }
            }
            String next = more && !rows.isEmpty() ? encode(new Cursor((String) rows.get(rows.size()-1).get("receivedAt"),
                    (String) rows.get(rows.size()-1).get("eventId"))) : null;
            return page(rows, next);
        }
    }

    private <T> Page<T> page(List<T> rows, String next) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("items", rows);
        response.put("nextCursor", next == null ? "" : next);
        enforceResponseBudget(response);
        return new Page<>(rows, next);
    }

    private void enforceResponseBudget(Object response) {
        try {
            if (mapper.writeValueAsBytes(response).length > MAX_RESPONSE_BYTES) {
                throw new HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE,
                        "Response exceeds 1 MiB; reduce limit or filters");
            }
        } catch (HttpStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialize query response", e);
        }
    }

    private static int limit(int value) {
        if (value < 1 || value > MAX_LIMIT) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "limit must be 1..100");
        return value;
    }
    private static HttpStatusException notFound() { return new HttpStatusException(HttpStatus.NOT_FOUND, "Match not found"); }
    private static String encode(Cursor c) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((c.time + "\n" + c.id).getBytes(StandardCharsets.UTF_8));
    }
    private static Cursor decode(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("\n", 2);
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) throw new IllegalArgumentException();
            return new Cursor(parts[0], parts[1]);
        } catch (RuntimeException invalid) { throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor"); }
    }
    private record Cursor(String time, String id) {}
    @Serdeable
    public record Page<T>(List<T> items, String nextCursor) {}
}
