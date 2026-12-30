package com.ia.tft.logs.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteEventRepositoryTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void migratesEmptyDatabaseAndPreservesOriginalJsonBytes() throws Exception {
        Path databaseFile = temporaryDirectory.resolve("events.db");
        SqliteDatabase database = new SqliteDatabase(databaseFile.toString());
        database.initialize();
        SqliteEventRepository repository = new SqliteEventRepository(database);

        String original = "{ \"schema_version\":\"1.0\", \"event_id\":\"evt-1\","
                + "\"event_type\":\"ppo.decision\",\"match\":{\"match_id\":\"match-1\"},"
                + "\"payload\":{\"unknown\":[1,true,null],\"logits\":[0.1,-0.2]} }";
        StoredEvent event = new StoredEvent(
                "evt-1", "match-1", "1.0", "ppo.decision", null,
                "2026-12-30T15:00:00Z", "viewer", "1.0", "session-1",
                null, null, "player-1", 2, 10L, 4L, 3L,
                "PRESERVE_WIN_STREAK", original
        );

        assertEquals(SqliteEventRepository.PersistResult.INSERTED, repository.persist(event));
        assertEquals(Optional.of(original), repository.findRawJson("evt-1"));
        assertEquals(SqliteEventRepository.PersistResult.DUPLICATE, repository.persist(event));

        StoredEvent changed = new StoredEvent(
                event.eventId(), event.matchId(), event.schemaVersion(), event.eventType(),
                event.occurredAt(), event.receivedAt(), event.producerName(), event.producerVersion(),
                event.sessionId(), event.engineInstanceId(), event.engineMatchId(), event.playerId(),
                event.seat(), event.globalSequence(), event.playerSequence(), event.decisionSequence(),
                event.strategy(), original.replace("0.1", "0.9")
        );
        assertEquals(SqliteEventRepository.PersistResult.CONFLICT, repository.persist(changed));

        try (Connection connection = database.openConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT event_count FROM matches WHERE match_id='match-1'")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
        database.checkpoint();
    }

    @Test
    void rerunningMigrationsIsSafeAndSchemaVersionIsRecorded() throws Exception {
        Path databaseFile = temporaryDirectory.resolve("migration.db");
        new SqliteDatabase(databaseFile.toString()).initialize();
        SqliteDatabase reopened = new SqliteDatabase(databaseFile.toString());
        reopened.initialize();

        try (Connection connection = reopened.openConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT version, description FROM schema_migrations")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt("version"));
            assertEquals("initial schema", result.getString("description"));
            assertTrue(result.next());
            assertEquals(2, result.getInt("version"));
            assertEquals("match finalization history", result.getString("description"));
            assertFalse(result.next());
        }
        reopened.checkpoint();
    }
}
