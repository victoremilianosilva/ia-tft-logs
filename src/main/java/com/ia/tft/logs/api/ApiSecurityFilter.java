package com.ia.tft.logs.api;

import io.micronaut.context.annotation.Value;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Filter("/**")
@Singleton
public class ApiSecurityFilter implements HttpServerFilter {
    private static final String INGEST_PATH = "/v1/ingest/";
    private static final String READ_PATH = "/api/";
    private static final String MCP_PATH = "/mcp";
    private final byte[] ingestTokenHash;
    private final byte[] readTokenHash;
    private final RequestRateLimiter rateLimiter;
    private final int ingestPerMinute;
    private final int readPerMinute;
    private final int globalPerMinute;
    private final boolean authDisabled;

    public ApiSecurityFilter(
            @Value("${security.tokens.ingest-sha256:}") String ingestHash,
            @Value("${security.tokens.read-sha256:}") String readHash,
            @Value("${security.auth.disabled:false}") boolean authDisabled,
            @Value("${security.rate-limit.ingest-per-minute:60}") int ingestPerMinute,
            @Value("${security.rate-limit.read-per-minute:120}") int readPerMinute,
            @Value("${security.rate-limit.global-per-minute:600}") int globalPerMinute,
            RequestRateLimiter rateLimiter) {
        this.ingestTokenHash = parseHash(ingestHash);
        this.readTokenHash = parseHash(readHash);
        this.authDisabled = authDisabled;
        this.ingestPerMinute = Math.max(1, ingestPerMinute);
        this.readPerMinute = Math.max(1, readPerMinute);
        this.globalPerMinute = Math.max(1, globalPerMinute);
        this.rateLimiter = rateLimiter;
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        String path = request.getPath();
        if (path.equals("/health/live") || path.equals("/health/ready")) return chain.proceed(request);

        boolean ingest = path.startsWith(INGEST_PATH);
        boolean read = path.startsWith(READ_PATH);
        boolean mcp = path.equals(MCP_PATH) || path.startsWith(MCP_PATH + "/");
        if (!ingest && !read && !mcp) return chain.proceed(request);

        if ((ingest && !request.getMethod().name().equals("POST"))
                || (read && !request.getMethod().name().equals("GET"))) {
            return Publishers.just(HttpResponse.status(HttpStatus.METHOD_NOT_ALLOWED));
        }

        if (authDisabled) {
            return allowByRateLimit(chain, request, ingest ? "ingest:test-mode" : "read:test-mode",
                    ingest ? ingestPerMinute : readPerMinute);
        }

        byte[] expected = ingest ? ingestTokenHash : readTokenHash;
        if (expected == null) return Publishers.just(HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE));

        String supplied = request.getHeaders().get(ingest ? "X-Ingest-Token" : "X-Read-Token");
        if (supplied == null || supplied.isBlank()) {
            return Publishers.just(HttpResponse.status(HttpStatus.UNAUTHORIZED));
        }

        byte[] suppliedHash = sha256(supplied);
        if (!MessageDigest.isEqual(expected, suppliedHash)) {
            return Publishers.just(HttpResponse.status(HttpStatus.UNAUTHORIZED));
        }
        String rateKey = (ingest ? "ingest:" : "read:") + HexFormat.of().formatHex(suppliedHash);
        return allowByRateLimit(chain, request, rateKey, ingest ? ingestPerMinute : readPerMinute);
    }

    private Publisher<MutableHttpResponse<?>> allowByRateLimit(ServerFilterChain chain, HttpRequest<?> request,
                                                                String rateKey, int limit) {
        if (!rateLimiter.allow(rateKey, limit) || !rateLimiter.allow("global", globalPerMinute)) {
            return Publishers.just(HttpResponse.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "60"));
        }
        return chain.proceed(request);
    }

    private static byte[] parseHash(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            byte[] decoded = HexFormat.of().parseHex(value.trim());
            return decoded.length == 32 ? decoded : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}