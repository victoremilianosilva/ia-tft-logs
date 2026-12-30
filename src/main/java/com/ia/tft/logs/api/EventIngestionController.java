package com.ia.tft.logs.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ia.tft.logs.persistence.SqliteEventRepository;
import com.ia.tft.logs.persistence.StoredEvent;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Controller("/v1/ingest")
public class EventIngestionController {
    static final int MAX_EVENTS = 256;
    static final int MAX_LINE_BYTES = 256 * 1024;
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private final SqliteEventRepository repository;
    private final ObjectMapper mapper;
    private final String ingestToken;

    public EventIngestionController(SqliteEventRepository repository, ObjectMapper mapper,
            @Value("${ingest.api-token:}") String ingestToken) {
        this.repository = repository;
        this.mapper = mapper;
        this.ingestToken = ingestToken;
    }

    @Post(uri = "/events", consumes = "application/x-ndjson", produces = MediaType.APPLICATION_JSON)
    public IngestionResponse ingest(@Nullable @Header("X-Ingest-Token") String suppliedToken, @Body byte[] body)
            throws SQLException {
        authenticate(suppliedToken);
        if (body == null || body.length == 0) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "NDJSON body is required");
        }
        if (body.length > MAX_BODY_BYTES) {
            throw new HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "Batch exceeds 4 MiB");
        }

        List<Line> lines = splitLines(body);
        if (lines.size() > MAX_EVENTS) {
            throw new HttpStatusException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, "Batch exceeds 256 events");
        }

        List<EventResult> results = new ArrayList<>(lines.size());
        for (int index = 0; index < lines.size(); index++) {
            Line line = lines.get(index);
            if (line.bytes().length == 0) {
                results.add(new EventResult(null, "rejected", "EMPTY_LINE", index));
                continue;
            }
            if (line.bytes().length > MAX_LINE_BYTES) {
                results.add(new EventResult(null, "rejected", "EVENT_TOO_LARGE", index));
                continue;
            }

            final String raw;
            try {
                raw = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(line.bytes())).toString();
            } catch (CharacterCodingException invalidUtf8) {
                results.add(new EventResult(null, "rejected", "INVALID_UTF8", index));
                continue;
            }

            try {
                Map<String, Object> envelope = mapper.readValue(raw, new TypeReference<>() {});
                StoredEvent event = toStoredEvent(envelope, raw);
                SqliteEventRepository.PersistResult persisted = repository.persist(event);
                String status = switch (persisted) {
                    case INSERTED -> "persisted";
                    case DUPLICATE -> "duplicate";
                    case CONFLICT -> "conflict";
                };
                results.add(new EventResult(event.eventId(), status,
                        persisted == SqliteEventRepository.PersistResult.CONFLICT
                                ? "EVENT_ID_PAYLOAD_MISMATCH" : null, index));
            } catch (InvalidEnvelope invalid) {
                results.add(new EventResult(invalid.eventId, "rejected", invalid.code, index));
            } catch (IOException malformedJson) {
                results.add(new EventResult(null, "rejected", "INVALID_JSON", index));
            }
        }
        return new IngestionResponse(UUID.randomUUID().toString(), results);
    }

    private void authenticate(String supplied) {
        if (ingestToken == null || ingestToken.isBlank()) {
            throw new HttpStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Ingestion token is not configured");
        }
        byte[] expected = ingestToken.getBytes(StandardCharsets.UTF_8);
        byte[] actual = supplied == null ? new byte[0] : supplied.getBytes(StandardCharsets.UTF_8);
        if (!java.security.MessageDigest.isEqual(expected, actual)) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Invalid ingestion token");
        }
    }

    private StoredEvent toStoredEvent(Map<String, Object> event, String raw) {
        String eventId = text(event.get("event_id"), "event_id", true);
        if (!isUuid(eventId)) throw invalid("INVALID_EVENT_ID", eventId);
        String schemaVersion = text(event.get("schema_version"), "schema_version", true);
        if (!"1.0".equals(schemaVersion)) throw invalid("UNSUPPORTED_SCHEMA_VERSION", eventId);
        String eventType = text(event.get("event_type"), "event_type", true);
        if (eventType.isBlank() || eventType.length() > 128) throw invalid("INVALID_EVENT_TYPE", eventId);

        Map<String, Object> match = object(event.get("match"), "match", eventId);
        String matchId = text(match.get("match_id"), "match.match_id", true);
        if (!isUuid(matchId)) throw invalid("INVALID_MATCH_ID", eventId);
        Map<String, Object> payload = object(event.get("payload"), "payload", eventId);

        String occurredAt = optionalText(event.get("occurred_at"), "occurred_at", eventId);
        if (occurredAt != null) {
            try { OffsetDateTime.parse(occurredAt); }
            catch (RuntimeException badDate) { throw invalid("INVALID_OCCURRED_AT", eventId); }
        }
        Map<String, Object> producer = optionalObject(event.get("producer"), "producer", eventId);
        Map<String, Object> identity = optionalObject(event.get("identity"), "identity", eventId);
        String playerId = optionalText(identity.get("player_id"), "identity.player_id", eventId);
        if (playerId != null && (playerId.isBlank() || playerId.length() > 128)) {
            throw invalid("INVALID_PLAYER_ID", eventId);
        }
        Integer seat = optionalInteger(identity.get("seat"), "identity.seat", 0, eventId);
        Long globalSequence = optionalLong(identity.get("global_sequence"), "identity.global_sequence", 1, eventId);
        Long playerSequence = optionalLong(identity.get("player_sequence"), "identity.player_sequence", 1, eventId);
        Long decisionSequence = optionalLong(identity.get("decision_sequence"), "identity.decision_sequence", 1, eventId);
        String strategy = optionalText(payload.get("active_strategy") != null
                ? payload.get("active_strategy") : payload.get("strategy"), "payload.strategy", eventId);

        return new StoredEvent(eventId, matchId, schemaVersion, eventType, occurredAt,
                Instant.now().toString(), optionalText(producer.get("name"), "producer.name", eventId),
                optionalText(producer.get("version"), "producer.version", eventId),
                optionalText(producer.get("session_id"), "producer.session_id", eventId),
                optionalText(match.get("engine_instance_id"), "match.engine_instance_id", eventId),
                optionalText(match.get("engine_match_id"), "match.engine_match_id", eventId),
                playerId, seat, globalSequence, playerSequence, decisionSequence, strategy, raw);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String field, String eventId) {
        if (!(value instanceof Map<?, ?> map)) throw invalid("INVALID_" + field.toUpperCase().replace('.', '_'), eventId);
        return (Map<String, Object>) map;
    }

    private static Map<String, Object> optionalObject(Object value, String field, String eventId) {
        return value == null ? Map.of() : object(value, field, eventId);
    }

    private static String text(Object value, String field, boolean required) {
        if (!(value instanceof String text) || (required && text.isBlank())) {
            throw invalid("INVALID_" + field.toUpperCase().replace('.', '_'), null);
        }
        return text;
    }

    private static String optionalText(Object value, String field, String eventId) {
        if (value == null) return null;
        if (!(value instanceof String text)) throw invalid("INVALID_" + field.toUpperCase().replace('.', '_'), eventId);
        return text;
    }

    private static Integer optionalInteger(Object value, String field, int minimum, String eventId) {
        Long number = optionalLong(value, field, minimum, eventId);
        if (number == null) return null;
        if (number > Integer.MAX_VALUE) throw invalid("INVALID_" + field.toUpperCase().replace('.', '_'), eventId);
        return number.intValue();
    }

    private static Long optionalLong(Object value, String field, long minimum, String eventId) {
        if (value == null) return null;
        if (!(value instanceof Number number)) throw invalid("INVALID_" + field.toUpperCase().replace('.', '_'), eventId);
        long result = number.longValue();
        if (number.doubleValue() != result || result < minimum) {
            throw invalid("INVALID_" + field.toUpperCase().replace('.', '_'), eventId);
        }
        return result;
    }

    private static boolean isUuid(String value) {
        try { UUID.fromString(value); return true; }
        catch (RuntimeException invalid) { return false; }
    }

    private static InvalidEnvelope invalid(String code, String eventId) {
        return new InvalidEnvelope(code, eventId);
    }

    private static List<Line> splitLines(byte[] body) {
        List<Line> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < body.length; i++) {
            if (body[i] == '\n') {
                int end = i;
                if (end > start && body[end - 1] == '\r') end--;
                lines.add(new Line(java.util.Arrays.copyOfRange(body, start, end)));
                start = i + 1;
            }
        }
        if (start < body.length) {
            lines.add(new Line(java.util.Arrays.copyOfRange(body, start, body.length)));
        }
        return lines;
    }

    private record Line(byte[] bytes) {}
    private static final class InvalidEnvelope extends RuntimeException {
        final String code;
        final String eventId;
        InvalidEnvelope(String code, String eventId) { this.code = code; this.eventId = eventId; }
    }

    @Serdeable
    public record EventResult(String eventId, String status, String code, int line) {}
    @Serdeable
    public record IngestionResponse(String batchId, List<EventResult> results) {}
}
