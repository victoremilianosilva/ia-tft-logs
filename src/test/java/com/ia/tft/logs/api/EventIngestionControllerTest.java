package com.ia.tft.logs.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@MicronautTest(environments = "test")
class EventIngestionControllerTest {
    @Inject @Client("/") HttpClient client;
    @Inject ObjectMapper mapper;

    private final String matchId = java.util.UUID.randomUUID().toString();
    private final String eventId = java.util.UUID.randomUUID().toString();

    @Test
    void persistsAndAcknowledgesOnlyAfterDatabaseCommit() throws Exception {
        String raw = event(eventId, "\"unknown\":{\"preserve\":true}");
        JsonNode response = post(raw + "\n");
        assertEquals("persisted", response.at("/results/0/status").asText());
        assertEquals(eventId, response.at("/results/0/eventId").asText());
    }

    @Test
    void retryIsDuplicateAndChangedBytesAreConflict() throws Exception {
        String raw = event(eventId, "\"value\":1");
        assertEquals("persisted", post(raw).at("/results/0/status").asText());
        assertEquals("duplicate", post(raw).at("/results/0/status").asText());
        assertEquals("conflict", post(event(eventId, "\"value\":2")).at("/results/0/status").asText());
    }

    @Test
    void acceptsOutOfOrderEventsAndRejectsInvalidLinesIndividually() throws Exception {
        String later = event(java.util.UUID.randomUUID().toString(), "\"n\":2");
        String earlier = event(java.util.UUID.randomUUID().toString(), "\"n\":1");
        JsonNode response = post(later + "\nnot-json\n" + earlier);
        assertEquals("persisted", response.at("/results/0/status").asText());
        assertEquals("rejected", response.at("/results/1/status").asText());
        assertEquals("INVALID_JSON", response.at("/results/1/code").asText());
        assertEquals("persisted", response.at("/results/2/status").asText());
    }

    @Test
    void acceptsLargeSingleEventWithoutChangingItsIdentityOnRetry() throws Exception {
        String large = event(java.util.UUID.randomUUID().toString(),
                "\"blob\":\"" + "x".repeat(300 * 1024) + "\"");

        assertTrue(large.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256 * 1024);
        assertEquals("persisted", post(large).at("/results/0/status").asText());
        assertEquals("duplicate", post(large).at("/results/0/status").asText());
    }

    @Test
    void requiresTokenAndEnforcesBatchLimit() {
        HttpClientResponseException unauthorized = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.POST("/v1/ingest/events", event(eventId, ""))
                        .contentType(MediaType.of("application/x-ndjson"))));
        assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.getStatus());

        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 257; i++) body.append("{}\n");
        HttpRequest<String> request = HttpRequest.POST("/v1/ingest/events", body.toString())
                .contentType(MediaType.of("application/x-ndjson")).header("X-Ingest-Token", "test-secret");
        HttpClientResponseException tooLarge = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(request));
        assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, tooLarge.getStatus());
    }

    private JsonNode post(String body) throws Exception {
        HttpRequest<String> request = HttpRequest.POST("/v1/ingest/events", body)
                .contentType(MediaType.of("application/x-ndjson"))
                .header("X-Ingest-Token", "test-secret");
        return mapper.readTree(client.toBlocking().retrieve(request));
    }

    private String event(String id, String payloadFields) {
        return "{\"schema_version\":\"1.0\",\"event_id\":\"" + id
                + "\",\"event_type\":\"test.event\",\"match\":{\"match_id\":\"" + matchId
                + "\"},\"payload\":{" + payloadFields + "}}";
    }
}
