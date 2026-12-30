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

@MicronautTest(propertySources = {}, properties = {"ingest.api-token=test-secret"})
class EventIngestionControllerTest {
    @Inject @Client("/") HttpClient client;
    @Inject ObjectMapper mapper;

    private static final String MATCH = "01941f00-1111-7000-8000-000000000001";
    private static final String EVENT = "01941f2e-7b31-7a22-9d8f-0b1a2c3d4e5f";

    @Test
    void persistsAndAcknowledgesOnlyAfterDatabaseCommit() throws Exception {
        String raw = event(EVENT, "\"unknown\":{\"preserve\":true}");
        JsonNode response = post(raw + "\n");
        assertEquals("persisted", response.at("/results/0/status").asText());
        assertEquals(EVENT, response.at("/results/0/eventId").asText());
    }

    @Test
    void retryIsDuplicateAndChangedBytesAreConflict() throws Exception {
        String raw = event(EVENT, "\"value\":1");
        assertEquals("persisted", post(raw).at("/results/0/status").asText());
        assertEquals("duplicate", post(raw).at("/results/0/status").asText());
        assertEquals("conflict", post(event(EVENT, "\"value\":2")).at("/results/0/status").asText());
    }

    @Test
    void acceptsOutOfOrderEventsAndRejectsInvalidLinesIndividually() throws Exception {
        String later = event("01941f2e-7b31-7a22-9d8f-0b1a2c3d4e60", "\"n\":2");
        String earlier = event("01941f2e-7b31-7a22-9d8f-0b1a2c3d4e61", "\"n\":1");
        JsonNode response = post(later + "\nnot-json\n" + earlier);
        assertEquals("persisted", response.at("/results/0/status").asText());
        assertEquals("rejected", response.at("/results/1/status").asText());
        assertEquals("INVALID_JSON", response.at("/results/1/code").asText());
        assertEquals("persisted", response.at("/results/2/status").asText());
    }

    @Test
    void requiresTokenAndEnforcesBatchLimit() {
        HttpClientResponseException unauthorized = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.POST("/v1/ingest/events", event(EVENT, ""))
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

    private static String event(String id, String payloadFields) {
        return "{\"schema_version\":\"1.0\",\"event_id\":\"" + id
                + "\",\"event_type\":\"test.event\",\"match\":{\"match_id\":\"" + MATCH
                + "\"},\"payload\":{" + payloadFields + "}}";
    }
}
