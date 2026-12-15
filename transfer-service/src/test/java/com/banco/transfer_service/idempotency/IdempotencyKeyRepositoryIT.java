package com.banco.transfer_service.idempotency;

import com.banco.transfer_service.support.PostgresIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotencyKeyRepositoryIT extends PostgresIntegrationTest {

    @Autowired
    private IdempotencyKeyRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM idempotency_keys");
    }

    @Test
    void purge_deletesOnlyRowsOlderThanCutoff() {
        UUID customerId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        insertKey(customerId, "old", Instant.now().minus(8, ChronoUnit.DAYS));
        insertKey(customerId, "recent", Instant.now().minus(1, ChronoUnit.DAYS));

        int deleted = repository.purge(Instant.now().minus(7, ChronoUnit.DAYS), 100);

        assertThat(deleted).isEqualTo(1);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(repository.existsById(new IdempotencyKeyId(customerId, "recent"))).isTrue();
        assertThat(repository.findOldestCreatedAt()).isNotNull();
    }

    private void insertKey(UUID customerId, String key, Instant createdAt) {
        jdbcTemplate.update(
                "INSERT INTO idempotency_keys (customer_id, idempotency_key, request_hash, status, created_at) " +
                        "VALUES (?, ?, ?, 'COMPLETED', ?)",
                customerId, key, "h".repeat(64), Timestamp.from(createdAt)
        );
    }
}
