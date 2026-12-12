package com.banco.api_gateway.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Limita por instancia las peticiones a la API publica. La clave es el sujeto
 * autenticado, o la IP remota si no hay sujeto, para que dos usuarios no
 * compartan cupo. No confia en X-Forwarded-For: detras de un proxy hay que
 * configurar el contenedor para resolver la IP real.
 */
@Component
// Spring Security registra su FilterChainProxy en -100; este filtro corre
// despues de autenticar y autorizar, pero antes del handler del gateway.
@Order(-90)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final String API_PREFIX = "/api/";
    private static final long PRUNE_INTERVAL = 1024;

    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final int capacity;
    private final long periodNanos;
    private final int maxEntries;
    private final LongSupplier nanoTime;
    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong requests = new AtomicLong();

    @Autowired
    public RateLimitFilter(
            ObjectMapper objectMapper,
            @Value("${gateway.rate-limit.enabled:true}") boolean enabled,
            @Value("${gateway.rate-limit.capacity:120}") int capacity,
            @Value("${gateway.rate-limit.period:1m}") Duration period,
            @Value("${gateway.rate-limit.max-entries:10000}") int maxEntries
    ) {
        this(objectMapper, enabled, capacity, period, maxEntries, System::nanoTime);
    }

    RateLimitFilter(
            ObjectMapper objectMapper,
            boolean enabled,
            int capacity,
            Duration period,
            int maxEntries,
            LongSupplier nanoTime
    ) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("gateway.rate-limit.capacity must be positive");
        }
        if (period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("gateway.rate-limit.period must be positive");
        }
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("gateway.rate-limit.max-entries must be positive");
        }
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.capacity = capacity;
        this.periodNanos = period.toNanos();
        this.maxEntries = maxEntries;
        this.nanoTime = nanoTime;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!enabled || !isApiRequest(request) || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        long now = nanoTime.getAsLong();
        if (requests.incrementAndGet() % PRUNE_INTERVAL == 0) {
            prune(now);
        }

        String key = keyFor(request);
        TokenBucket bucket = buckets.get(key);
        if (bucket == null && buckets.size() >= maxEntries) {
            prune(now);
            if (buckets.size() >= maxEntries) {
                reject(request, response, 1);
                return;
            }
        }
        if (bucket == null) {
            bucket = buckets.computeIfAbsent(key, ignored -> new TokenBucket(capacity, now));
        }

        Consumption consumption = bucket.tryConsume(capacity, periodNanos, now);
        response.setHeader("X-RateLimit-Limit", Integer.toString(capacity));
        if (!consumption.allowed()) {
            reject(request, response, consumption.retryAfterSeconds());
            return;
        }

        response.setHeader("X-RateLimit-Remaining", Long.toString(consumption.remaining()));
        filterChain.doFilter(request, response);
    }

    private boolean isApiRequest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith(API_PREFIX);
    }

    private String keyFor(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)) {
            return "user:" + authentication.getName();
        }
        return "ip:" + request.getRemoteAddr();
    }

    private void prune(long now) {
        long idleNanos = periodNanos * 2;
        buckets.entrySet().removeIf(entry -> entry.getValue().isIdle(now, idleNanos));
    }

    private void reject(HttpServletRequest request, HttpServletResponse response,
                        long retryAfterSeconds) throws IOException {
        ProblemDetail problem = SecurityProblems.tooManyRequests("Too many requests, retry later");
        problem.setInstance(URI.create(request.getRequestURI()));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Retry-After", Long.toString(Math.max(1, retryAfterSeconds)));
        response.setHeader("X-RateLimit-Remaining", "0");
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    private record Consumption(boolean allowed, long remaining, long retryAfterSeconds) {
    }

    private static final class TokenBucket {

        private double tokens;
        private long lastAccess;

        private TokenBucket(int capacity, long now) {
            this.tokens = capacity;
            this.lastAccess = now;
        }

        private synchronized Consumption tryConsume(int capacity, long periodNanos, long now) {
            refill(capacity, periodNanos, now);
            lastAccess = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return new Consumption(true, (long) tokens, 0);
            }
            double missing = 1.0 - tokens;
            long retryAfter = (long) Math.ceil(missing * periodNanos / capacity / 1_000_000_000.0);
            return new Consumption(false, 0, Math.max(1, retryAfter));
        }

        private synchronized boolean isIdle(long now, long idleNanos) {
            return now - lastAccess > idleNanos;
        }

        private void refill(int capacity, long periodNanos, long now) {
            long elapsed = now - lastAccess;
            if (elapsed <= 0) {
                return;
            }
            double rate = (double) capacity / periodNanos;
            tokens = Math.min(capacity, tokens + elapsed * rate);
        }
    }
}
