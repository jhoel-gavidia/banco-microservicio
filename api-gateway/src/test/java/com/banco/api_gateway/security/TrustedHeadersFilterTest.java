package com.banco.api_gateway.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TrustedHeadersFilterTest {

    private final TrustedHeadersFilter filter = new TrustedHeadersFilter();

    @Test
    void stripsCustomerIdBeforeForwarding() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TrustedHeadersFilter.CUSTOMER_ID_HEADER, "forged-customer");
        request.addHeader("Authorization", "Bearer token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader(TrustedHeadersFilter.CUSTOMER_ID_HEADER)).isNull();
        assertThat(downstream.get().getHeaders(TrustedHeadersFilter.CUSTOMER_ID_HEADER).hasMoreElements())
                .isFalse();
        assertThat(java.util.Collections.list(downstream.get().getHeaderNames()))
                .doesNotContain(TrustedHeadersFilter.CUSTOMER_ID_HEADER);
        assertThat(downstream.get().getHeader("Authorization")).isEqualTo("Bearer token");
    }

    @Test
    void stripsHeaderCaseInsensitively() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("x-customer-id", "forged-customer");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader("X-Customer-Id")).isNull();
    }
}
