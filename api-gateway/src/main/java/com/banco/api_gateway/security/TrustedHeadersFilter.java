package com.banco.api_gateway.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Removes headers that are only trusted between internal services. A client
 * must never be able to impersonate a customer by sending X-Customer-Id.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TrustedHeadersFilter extends OncePerRequestFilter {

    public static final String CUSTOMER_ID_HEADER = "X-Customer-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        filterChain.doFilter(new SanitizedRequest(request), response);
    }

    private static final class SanitizedRequest extends HttpServletRequestWrapper {

        private SanitizedRequest(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return isTrustedHeader(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return isTrustedHeader(name)
                    ? Collections.emptyEnumeration()
                    : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = Collections.list(super.getHeaderNames()).stream()
                    .filter(name -> !isTrustedHeader(name))
                    .toList();
            return Collections.enumeration(names);
        }

        private static boolean isTrustedHeader(String name) {
            return CUSTOMER_ID_HEADER.equalsIgnoreCase(name);
        }
    }
}
