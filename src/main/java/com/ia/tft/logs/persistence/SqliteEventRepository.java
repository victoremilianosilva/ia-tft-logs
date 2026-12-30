package com.ia.tft.logs.persistence;

import jakarta.inject.Singleton;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.Optional;

@Singleton
public class SqliteEventRepository {
    public enum PersistResult { INSERTED, DUPLICATE, CONFLICT }

    private final SqliteDatabase database;

    public SqliteEventRepository(SqliteDatabase database) {
        this.database = database;
    }

    public PersistResult persist(StoredEvent event) throws SQLException {
        String hash = sha256(event.rawJson());
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement existing = connection.prepareStatement(
                        "SELECT raw_json, raw_sha256 FROM ingested_events WHERE event_id = ?")) {
                    existing.setString(1, event.eventId());
                    try (ResultSet result = existing.executeQuery()) {
                        if (result.next()) {
                            boolean same = hash.equals(result.getString("raw_sha256"))
                                    && event.rawJson().equals(result.getString("raw_json"));
                            connection.rollback();
                            return same ? PersistResult.DUPLICATE : PersistResult.CONFLICT;
                        }
                    }
                }

                try (PreparedStatement match = connection.prepareStatement("""
                        INSERT INTO matches(match_id, first_received_at, last_received_at, event_count)
                        VALUES (?, ?, ?, 1)
                        ON CONFLICT(match_id) DO UPDATE SET
                            last_received_at = excluded.last_received_at,
                            event_count = matches.event_count + 1
                        """)) {
                    match.setString(1, event.matchId());
                    match.setString(2, event.receivedAt());
                    match.setString(3, event.receivedAt());
                    match.executeUpdate();
                }

                if (event.playerId() != null) {
                    try (PreparedStatement player = connection.prepareStatement("""
                            INSERT INTO match_players(match_id, player_id, seat, first_seen_at, last_seen_at)
                            VALUES (?, ?, ?, ?, ?)
                            ON CONFLICT(match_id, player_id) DO UPDATE SET
                                seat = COALESCE(excluded.seat, match_players.seat),
                                last_seen_at = excluded.last_seen_at
                            """)) {
                        player.setString(1, event.matchId());
                        player.setString(2, event.playerId());
                        nullableInt(player, 3, event.seat());
                        player.setString(4, event.receivedAt());
                        player.setString(5, event.receivedAt());
                        player.executeUpdate();
                    }
                }

                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO ingested_events(
                            event_id, match_id, schema_version, event_type, occurred_at, received_at,
                            producer_name, producer_version, session_id, engine_instance_id, engine_match_id,
                            player_id, seat, global_sequence, player_sequence, decision_sequence,
                            raw_json, raw_sha256
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    insert.setString(1, event.eventId());
                    insert.setString(2, event.matchId());
                    insert.setString(3, event.schemaVersion());
                    insert.setString(4, event.eventType());
                    insert.setString(5, event.occurredAt());
                    insert.setString(6, event.receivedAt());
                    insert.setString(7, event.producerName());
                    insert.setString(8, event.producerVersion());
                    insert.setString(9, event.sessionId());
                    insert.setString(10, event.engineInstanceId());
                    insert.setString(11, event.engineMatchId());
                    insert.setString(12, event.playerId());
                    nullableInt(insert, 13, event.seat());
                    nullableLong(insert, 14, event.globalSequence());
                    nullableLong(insert, 15, event.playerSequence());
                    nullableLong(insert, 16, event.decisionSequence());
                    insert.setString(17, event.rawJson());
                    insert.setString(18, hash);
                    insert.executeUpdate();
                }

                if (event.playerId() != null) {
                    try (PreparedStatement playerEvent = connection.prepareStatement("""
                            INSERT INTO player_events(event_id, match_id, player_id, player_sequence,
                                event_type, occurred_at, received_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            """)) {
                        playerEvent.setString(1, event.eventId());
                        playerEvent.setString(2, event.matchId());
                        playerEvent.setString(3, event.playerId());
                        nullableLong(playerEvent, 4, event.playerSequence());
                        playerEvent.setString(5, event.eventType());
                        playerEvent.setString(6, event.occurredAt());
                        playerEvent.setString(7, event.receivedAt());
                        playerEvent.executeUpdate();
                    }
                }

                try (PreparedStatement sessionEvent = connection.prepareStatement("""
                        INSERT INTO session_events(event_id, match_id, session_id, global_sequence,
                            event_type, occurred_at, received_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    sessionEvent.setString(1, event.eventId());
                    sessionEvent.setString(2, event.matchId());
                    sessionEvent.setString(3, event.sessionId());
                    nullableLong(sessionEvent, 4, event.globalSequence());
                    sessionEvent.setString(5, event.eventType());
                    sessionEvent.setString(6, event.occurredAt());
                    sessionEvent.setString(7, event.receivedAt());
                    sessionEvent.executeUpdate();
                }

                if ("ppo.decision".equals(event.eventType())) {
                    try (PreparedStatement decision = connection.prepareStatement("""
                            INSERT INTO decision_contexts(event_id, match_id, player_id,
                                decision_sequence, strategy, raw_context_json)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)) {
                        decision.setString(1, event.eventId());
                        decision.setString(2, event.matchId());
                        decision.setString(3, event.playerId());
                        nullableLong(decision, 4, event.decisionSequence());
                        decision.setString(5, event.strategy());
                        decision.setString(6, event.rawJson());
                        decision.executeUpdate();
                    }
                }

                if ("diagnostic.recorded".equals(event.eventType())) {
                    try (PreparedStatement diagnostic = connection.prepareStatement("""
                            INSERT INTO diagnostics(event_id, match_id, player_id,
                                diagnostic_type, received_at, raw_json)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)) {
                        diagnostic.setString(1, event.eventId());
                        diagnostic.setString(2, event.matchId());
                        diagnostic.setString(3, event.playerId());
                        diagnostic.setString(4, event.eventType());
                        diagnostic.setString(5, event.receivedAt());
                        diagnostic.setString(6, event.rawJson());
                        diagnostic.executeUpdate();
                    }
                }

                try (PreparedStatement integrity = connection.prepareStatement("""
                        INSERT OR IGNORE INTO match_integrity(match_id, status, updated_at)
                        VALUES (?, 'open', ?)
                        """)) {
                    integrity.setString(1, event.matchId());
                    integrity.setString(2, event.receivedAt());
                    integrity.executeUpdate();
                }

                try (PreparedStatement lateEvent = connection.prepareStatement("""
                        UPDATE match_integrity SET status = 'finalization_pending', updated_at = ?
                        WHERE match_id = ? AND status IN ('complete', 'incomplete', 'conflict')
                        """)) {
                    lateEvent.setString(1, event.receivedAt());
                    lateEvent.setString(2, event.matchId());
                    if (lateEvent.executeUpdate() > 0) {
                        try (PreparedStatement history = connection.prepareStatement("""
                                INSERT INTO match_finalization_history(match_id, action, status, result_json, created_at)
                                VALUES (?, 'late_event', 'finalization_pending', ?, ?)
                                """)) {
                            history.setString(1, event.matchId());
                            history.setString(2, "{\"reason\":\"late_event_received\",\"eventId\":\"" + event.eventId() + "\"}");
                            history.setString(3, event.receivedAt());
                            history.executeUpdate();
                        }
                    }
                }

                connection.commit();
                return PersistResult.INSERTED;
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    public Optional<String> findRawJson(String eventId) throws SQLException {
        try (Connection connection = database.openConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT raw_json FROM ingested_events WHERE event_id = ?")) {
            query.setString(1, eventId);
            try (ResultSet result = query.executeQuery()) {
                return result.next() ? Optional.of(result.getString(1)) : Optional.empty();
            }
        }
    }

    private static void nullableInt(PreparedStatement statement, int index, Integer value) throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.INTEGER);
        else statement.setInt(index, value);
    }

    private static void nullableLong(PreparedStatement statement, int index, Long value) throws SQLException {
        if (value == null) statement.setNull(index, java.sql.Types.BIGINT);
        else statement.setLong(index, value);
    }

    private static String sha256(String rawJson) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(rawJson.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
    }
}
