package com.ia.tft.logs.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.annotation.Factory;
import jakarta.inject.Singleton;

@Factory
public class JacksonObjectMapperFactory {
    @Singleton
    ObjectMapper objectMapper() {
        return new ObjectMapper();
    }
}
