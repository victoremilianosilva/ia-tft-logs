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
import java.util.*;

@Controller("/api/v1/matches")
@ExecuteOn("bounded-db")
public class MatchIntegrityHistoryController {
    private final SqliteDatabase database;
    private final ObjectMapper mapper;

    public MatchIntegrityHistoryController(SqliteDatabase database, ObjectMapper mapper) {
        this.database = database;
        this.mapper = mapper;
    }

    @Get("/{matchId}/integrity/history")
    public HistoryPage history(@PathVariable String matchId,
            @QueryValue(defaultValue = "50") int limit,
            @QueryValue(defaultValue = "") String cursor) throws SQLException {
        if (limit < 1 || limit > 100) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "limit must be 1..100");
        long before = Long.MAX_VALUE;
        if (cursor != null && !cursor.isBlank()) {
            try {
                before = Long.parseLong(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
            } catch (RuntimeException invalid) {
                throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
            }
            if (before < 1) throw new HttpStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
        }
        try (Connection connection = database.openConnection()) {
            try (PreparedStatement exists = connection.prepareStatement("SELECT 1 FROM matches WHERE match_id = ?")) {
                exists.setString(1, matchId);
                try (ResultSet rs = exists.executeQuery()) {
                    if (!rs.next()) throw new HttpStatusException(HttpStatus.NOT_FOUND, "Match not found");
                }
            }
            try (PreparedStatement query = connection.prepareStatement("""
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
    }

    @Serdeable
    public record HistoryPage(List<Map<String, Object>> items, String nextCursor) {}
}
