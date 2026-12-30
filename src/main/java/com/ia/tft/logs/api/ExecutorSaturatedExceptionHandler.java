package com.ia.tft.logs.api;

import io.micronaut.context.annotation.Produces;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

import java.util.concurrent.RejectedExecutionException;

@Produces
@Singleton
public class ExecutorSaturatedExceptionHandler
        implements ExceptionHandler<RejectedExecutionException, HttpResponse<?>> {
    @Override
    public HttpResponse<?> handle(HttpRequest request, RejectedExecutionException exception) {
        return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "1");
    }
}
