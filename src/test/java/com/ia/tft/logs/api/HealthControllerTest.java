package com.ia.tft.logs.api;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import io.micronaut.http.HttpStatus;
import com.ia.tft.logs.persistence.SqliteDatabase;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.assertEquals;
@MicronautTest
class HealthControllerTest {
    @Inject
    @Client("/")
    HttpClient client;
    @Test
    void livenessEndpointReturnsHealthyStatus() {
        HealthController.HealthStatus response = client.toBlocking()
            .retrieve(HttpRequest.GET("/health/live"), HealthController.HealthStatus.class);
        assertEquals("ok", response.status());
        assertEquals("live", response.check());
    }
    @Test
    void readinessEndpointChecksSqliteAndIsAvailable() {
        HealthController.HealthStatus response = client.toBlocking()
            .retrieve(HttpRequest.GET("/health/ready"), HealthController.HealthStatus.class);
        assertEquals("ok", response.status());
        assertEquals("ready", response.check());
    }
}
