package com.banco.transfer_service.correlation;

import org.slf4j.MDC;

import java.util.UUID;
import java.util.regex.Pattern;

public final class CorrelationContext {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";
    private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    private CorrelationContext() {
    }

    public static void set(String correlationId) {
        MDC.put(MDC_KEY, correlationId);
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    public static String getOrGenerate() {
        String correlationId = current();
        if (correlationId == null || !VALID.matcher(correlationId).matches()) {
            return UUID.randomUUID().toString();
        }
        return correlationId;
    }

    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        return VALID.matcher(trimmed).matches() ? trimmed : null;
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
