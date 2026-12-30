package com.ia.tft.logs.api;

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
class ApiSecurityFilterTest {
    @Inject @Client("/") HttpClient client;

    @Test
    void readEndpointsRequireReadScope() {
        assertEquals(HttpStatus.UNAUTHORIZED, status(() ->
                client.toBlocking().exchange(HttpRequest.GET("/api/v1/matches"))));
        assertEquals(HttpStatus.UNAUTHORIZED, status(() ->
                client.toBlocking().exchange(HttpRequest.GET("/api/v1/matches")
                        .header("X-Read-Token", "test-secret"))));
        assertDoesNotThrow(() -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/matches")
                .header("X-Read-Token", "read-secret")));
    }

    @Test
    void ingestionEndpointRejectsReadScope() {
        HttpRequest<String> request = HttpRequest.POST("/v1/ingest/events", "{}")
                .contentType(MediaType.of("application/x-ndjson"))
                .header("X-Ingest-Token", "read-secret");
        assertEquals(HttpStatus.UNAUTHORIZED, status(() -> client.toBlocking().exchange(request)));
    }

    private HttpStatus status(org.junit.jupiter.api.function.Executable call) {
        HttpClientResponseException error = assertThrows(HttpClientResponseException.class, call);
        return error.getStatus();
    }
}
