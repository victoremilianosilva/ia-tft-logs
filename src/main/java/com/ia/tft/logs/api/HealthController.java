package com.ia.tft.logs.api;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.serde.annotation.Serdeable;
@Controller("/health")
public class HealthController {
    @Get(uri = "/live", produces = MediaType.APPLICATION_JSON)
    public HealthStatus live() {
        return new HealthStatus("ok", "live");
    }
    @Get(uri = "/ready", produces = MediaType.APPLICATION_JSON)
    public HealthStatus ready() {
        // Deliberately cheap: API-02 has no database or external dependency.
        return new HealthStatus("ok", "ready");
    }
    @Serdeable
    public record HealthStatus(String status, String check) {}
}
