package com.banco.account_service.ledger;

import com.banco.account_service.correlation.CorrelationContext;
import com.banco.account_service.ledger.dto.LedgerEntryResponse;
import com.banco.account_service.ledger.exception.DuplicateReferenceException;
import com.banco.account_service.ledger.service.LedgerService;
import com.banco.account_service.security.CustomerContext;
import com.banco.account_service.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Sql(scripts = "/clean-db.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
class LedgerTechnicalReferenceIT extends PostgresIntegrationTest {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final UUID actorId = UUID.randomUUID();
    private final CustomerContext internal = new CustomerContext(null, actorId, false, true);

    @Test
    void sameUserReferenceWithDifferentTechnicalReferences_doesNotCollide() {
        CorrelationContext.set("corr-it-37");
        try {
            UUID accountId = insertAccount();

            LedgerEntryResponse first = ledgerService.deposit(
                    accountId, new BigDecimal("10.00"), "EUR", "Alquiler",
                    "TRF-" + UUID.randomUUID() + "-DEBIT", "key-1", internal
            );
            LedgerEntryResponse second = ledgerService.deposit(
                    accountId, new BigDecimal("10.00"), "EUR", "Alquiler",
                    "TRF-" + UUID.randomUUID() + "-DEBIT", "key-2", internal
            );

            assertThat(first.reference()).isEqualTo("Alquiler");
            assertThat(second.reference()).isEqualTo("Alquiler");
            assertThat(first.technicalReference()).startsWith("TRF-");
            assertThat(second.technicalReference()).startsWith("TRF-");

            Integer count = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM ledger_entries WHERE account_id = ?", Integer.class, accountId
            );
            assertThat(count).isEqualTo(2);

            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT reference, user_reference, actor_id, actor_type, correlation_id, source FROM ledger_entries WHERE id = ?",
                    first.id()
            );
            assertThat(row.get("reference")).isEqualTo(first.technicalReference());
            assertThat(row.get("user_reference")).isEqualTo("Alquiler");
            assertThat(row.get("actor_id")).isEqualTo(actorId);
            assertThat(row.get("actor_type")).isEqualTo("INTERNAL");
            assertThat(row.get("correlation_id")).isEqualTo("corr-it-37");
            assertThat(row.get("source")).isEqualTo("INTERNAL");
        } finally {
            CorrelationContext.clear();
        }
    }

    @Test
    void duplicateTechnicalReference_isRejectedEvenWithDifferentUserReference() {
        UUID accountId = insertAccount();
        String technical = "TRF-" + UUID.randomUUID() + "-DEBIT";

        ledgerService.deposit(
                accountId, new BigDecimal("10.00"), "EUR", "Alquiler",
                technical, "key-1", internal
        );

        assertThatThrownBy(() -> ledgerService.deposit(
                accountId, new BigDecimal("10.00"), "EUR", "Otra cosa",
                technical, "key-2", internal
        )).isInstanceOf(DuplicateReferenceException.class);
    }

    @Test
    void movementWithoutTechnicalReference_keepsHistoricalBehaviour() {
        UUID accountId = insertAccount();

        LedgerEntryResponse response = ledgerService.deposit(
                accountId, new BigDecimal("10.00"), "EUR", "CASH-1",
                null, "key-1", internal
        );

        assertThat(response.reference()).isEqualTo("CASH-1");
        assertThat(response.technicalReference()).isEqualTo("CASH-1");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT reference, user_reference FROM ledger_entries WHERE id = ?",
                response.id()
        );
        assertThat(row.get("reference")).isEqualTo("CASH-1");
        assertThat(row.get("user_reference")).isEqualTo("CASH-1");
    }

    private UUID insertAccount() {
        return jdbcTemplate.queryForObject(
                "INSERT INTO accounts (customer_id, number, currency) VALUES (?, ?, 'EUR') RETURNING id",
                UUID.class,
                UUID.randomUUID(),
                "TRF-IT-" + UUID.randomUUID().toString().substring(0, 12)
        );
    }
}
