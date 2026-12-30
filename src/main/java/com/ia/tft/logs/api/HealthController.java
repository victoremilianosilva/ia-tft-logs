package com.ia.tft.logs.api;

import com.ia.tft.logs.persistence.SqliteDatabase;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.serde.annotation.Serdeable;

@Controller("/health")
public class HealthController {
    private final SqliteDatabase database;

    public HealthController(SqliteDatabase database) {
        this.database = database;
    }

    @Get(uri = "/live", produces = MediaType.APPLICATION_JSON)
    public HealthStatus live() {
        return new HealthStatus("ok", "live");
    }

    @Get(uri = "/ready", produces = MediaType.APPLICATION_JSON)
    public HttpResponse<HealthStatus> ready() {
        if (!database.isReady()) {
            return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(new HealthStatus("unavailable", "sqlite"));
        }
        return HttpResponse.ok(new HealthStatus("ok", "ready"));
    }

    @Serdeable
    public record HealthStatus(String status, String check) {}
}
