package com.banco.account_service.idempotency;

import com.banco.account_service.support.PostgresIntegrationTest;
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
        jdbcTemplate.update("DELETE FROM ledger_entries");
        jdbcTemplate.update("DELETE FROM accounts");
    }

    @Test
    void purge_deletesOnlyRowsOlderThanCutoff() {
        UUID accountId = seedAccount();
        UUID customerId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

        insertKey(customerId, accountId, "old", Instant.now().minus(8, ChronoUnit.DAYS));
        insertKey(customerId, accountId, "recent", Instant.now().minus(1, ChronoUnit.DAYS));

        int deleted = repository.purge(Instant.now().minus(7, ChronoUnit.DAYS), 100);

        assertThat(deleted).isEqualTo(1);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(repository.existsById(new IdempotencyKeyId(customerId, accountId, "recent"))).isTrue();
        assertThat(repository.findOldestCreatedAt()).isNotNull();
    }

    private UUID seedAccount() {
        UUID accountId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO accounts (id, customer_id, number, currency, balance, status, version) " +
                        "VALUES (?, ?, ?, 'EUR', 0, 'ACTIVE', 0)",
                accountId,
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                "ES00" + accountId.toString().replace("-", "").substring(0, 20)
        );
        return accountId;
    }

    private void insertKey(UUID customerId, UUID accountId, String key, Instant createdAt) {
        jdbcTemplate.update(
                "INSERT INTO idempotency_keys (customer_id, account_id, idempotency_key, request_hash, status, created_at) " +
                        "VALUES (?, ?, ?, ?, 'COMPLETED', ?)",
                customerId, accountId, key, "h".repeat(64), Timestamp.from(createdAt)
        );
    }
}
