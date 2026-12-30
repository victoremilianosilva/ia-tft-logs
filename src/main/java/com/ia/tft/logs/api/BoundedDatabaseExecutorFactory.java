package com.ia.tft.logs.api;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Factory
public class BoundedDatabaseExecutorFactory {
    @Bean(preDestroy = "shutdown")
    @Singleton
    @Named("bounded-db")
    public ThreadPoolExecutor boundedDatabaseExecutor(
            @Value("${security.executor.threads:4}") int threads,
            @Value("${security.executor.queue-capacity:32}") int queueCapacity) {
        return create(Math.min(8, Math.max(1, threads)), Math.min(128, Math.max(1, queueCapacity)));
    }

    static ThreadPoolExecutor create(int threads, int queueCapacity) {
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory factory = task -> {
            Thread thread = new Thread(task, "tft-db-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), factory, new ThreadPoolExecutor.AbortPolicy());
    }
}
