package com.banco.api_gateway.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimitFilterTest {

    private final AtomicLong clock = new AtomicLong();
    private final AtomicInteger downstream = new AtomicInteger();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void allowsRequestsUpToCapacityThenReturnsProblemDetail() throws Exception {
        RateLimitFilter filter = filter(true, 2, Duration.ofSeconds(1));
        authenticate("alice");

        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
        MockHttpServletResponse second = call(filter, "/api/v1/accounts", "10.0.0.1");
        assertThat(second.getStatus()).isEqualTo(200);
        assertThat(second.getHeader("X-RateLimit-Remaining")).isEqualTo("0");

        MockHttpServletResponse limited = call(filter, "/api/v1/accounts", "10.0.0.1");
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getContentType()).startsWith("application/problem+json");
        assertThat(limited.getHeader("Retry-After")).isEqualTo("1");
        assertThat(limited.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(limited.getContentAsString())
                .contains("https://banco.local/problems/too-many-requests")
                .contains("Too many requests");
        assertThat(downstream.get()).isEqualTo(2);
    }

    @Test
    void refillsAfterTheConfiguredPeriod() throws Exception {
        RateLimitFilter filter = filter(true, 1, Duration.ofSeconds(1));
        authenticate("alice");

        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(429);

        clock.addAndGet(Duration.ofSeconds(1).toNanos());

        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
    }

    @Test
    void differentUsersHaveIndependentBuckets() throws Exception {
        RateLimitFilter filter = filter(true, 1, Duration.ofSeconds(1));

        authenticate("alice");
        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(429);

        authenticate("bob");
        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
    }

    @Test
    void unauthenticatedRequestsUseRemoteAddress() throws Exception {
        RateLimitFilter filter = filter(true, 1, Duration.ofSeconds(1));

        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(call(filter, "/api/v1/accounts", "10.0.0.2").getStatus()).isEqualTo(200);
        assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(429);
    }

    @Test
    void spoofedForwardedForDoesNotBypassTheLimit() throws Exception {
        RateLimitFilter filter = filter(true, 1, Duration.ofSeconds(1));
        authenticate("alice");

        MockHttpServletRequest first = request("/api/v1/accounts", "10.0.0.1");
        first.addHeader("X-Forwarded-For", "203.0.113.1");
        filter.doFilter(first, new MockHttpServletResponse(), (req, res) -> downstream.incrementAndGet());

        MockHttpServletRequest second = request("/api/v1/accounts", "10.0.0.1");
        second.addHeader("X-Forwarded-For", "203.0.113.2");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(second, response, (req, res) -> downstream.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(429);
    }

    @Test
    void nonApiPathsAreNotLimited() throws Exception {
        RateLimitFilter filter = filter(true, 1, Duration.ofSeconds(1));

        assertThat(call(filter, "/actuator/health", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(call(filter, "/actuator/health", "10.0.0.1").getStatus()).isEqualTo(200);
        assertThat(downstream.get()).isEqualTo(2);
    }

    @Test
    void disabledFilterPassesEveryRequest() throws Exception {
        RateLimitFilter filter = filter(false, 1, Duration.ofSeconds(1));

        for (int i = 0; i < 5; i++) {
            assertThat(call(filter, "/api/v1/accounts", "10.0.0.1").getStatus()).isEqualTo(200);
        }
        assertThat(downstream.get()).isEqualTo(5);
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> filter(true, 0, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> filter(true, 1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RateLimitFilter filter(boolean enabled, int capacity, Duration period) {
        return new RateLimitFilter(
                JsonMapper.builder().build(),
                enabled,
                capacity,
                period,
                100,
                clock::get
        );
    }

    private MockHttpServletResponse call(RateLimitFilter filter, String path, String remoteAddress)
            throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(path, remoteAddress), response,
                (req, res) -> downstream.incrementAndGet());
        return response;
    }

    private MockHttpServletRequest request(String path, String remoteAddress) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRemoteAddr(remoteAddress);
        return request;
    }

    private void authenticate(String user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, "n/a", List.of())
        );
    }
}
