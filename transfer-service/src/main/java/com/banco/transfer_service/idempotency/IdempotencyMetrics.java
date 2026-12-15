package com.banco.transfer_service.idempotency;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class IdempotencyMetrics {

    private final IdempotencyKeyRepository repository;
    private final AtomicLong total = new AtomicLong();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();
    private final Counter purged;

    public IdempotencyMetrics(IdempotencyKeyRepository repository, MeterRegistry registry) {
        this.repository = repository;
        this.purged = Counter.builder("idempotency.keys.purged")
                .description("Claves de idempotencia eliminadas por retencion")
                .register(registry);
        Gauge.builder("idempotency.keys.total", total, AtomicLong::get)
                .description("Claves de idempotencia almacenadas")
                .register(registry);
        Gauge.builder("idempotency.keys.oldest.age.seconds", oldestAgeSeconds, AtomicLong::get)
                .description("Edad de la clave de idempotencia mas antigua")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${idempotency.metrics.refresh-interval:60s}")
    public void refresh() {
        total.set(repository.count());
        Instant oldest = repository.findOldestCreatedAt();
        if (oldest == null) {
            oldestAgeSeconds.set(0);
            return;
        }
        Duration age = Duration.between(oldest, Instant.now());
        oldestAgeSeconds.set(Math.max(0, age.getSeconds()));
    }

    public void purged(int count) {
        if (count > 0) {
            purged.increment(count);
        }
    }
}
