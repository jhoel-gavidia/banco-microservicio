package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.client.AccountServiceClient;
import com.banco.transfer_service.client.dto.AccountSummary;
import com.banco.transfer_service.security.CustomerContext;
import com.banco.transfer_service.support.PostgresIntegrationTest;
import com.banco.transfer_service.transfer.dto.CreateTransferRequest;
import com.banco.transfer_service.transfer.dto.TransferResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@TestPropertySource(properties = {
        "outbox.publisher.enabled=false",
        "spring.datasource.hikari.maximum-pool-size=4",
        "spring.datasource.hikari.connection-timeout=500"
})
class TransferCreateTransactionIT extends PostgresIntegrationTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();

    @Autowired
    private TransferService transferService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private AccountServiceClient accountServiceClient;

    private final CustomerContext customer = new CustomerContext(CUSTOMER, false);

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute(
                "TRUNCATE TABLE transfer_receipts, outbox_events, idempotency_keys, transfers "
                        + "RESTART IDENTITY CASCADE"
        );
    }

    @Test
    void slowAccountServiceDoesNotHoldDatabaseConnections() throws Exception {
        int concurrency = 4;
        CountDownLatch arrived = new CountDownLatch(concurrency);
        CountDownLatch release = new CountDownLatch(1);

        when(accountServiceClient.getAccountSummary(any(UUID.class))).thenAnswer(invocation -> {
            UUID accountId = invocation.getArgument(0);
            if (accountId.equals(SOURCE)) {
                arrived.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("timed out waiting to release account-service");
                }
            }
            return new AccountSummary(accountId, CUSTOMER, "EUR", "ACTIVE");
        });

        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<TransferResponse>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                String key = "pool-" + i;
                futures.add(executor.submit(() -> transferService.create(
                        new CreateTransferRequest(
                                SOURCE, TARGET, new BigDecimal("1.00"), "EUR", "TRX-POOL"
                        ),
                        customer,
                        key
                )));
            }

            assertThat(arrived.await(10, TimeUnit.SECONDS)).isTrue();

            // Con el flujo anterior las 4 conexiones del pool estaban tomadas
            // por las transacciones que esperaban a account-service y este
            // select fallaba a los 500 ms. Ahora debe responder de inmediato.
            Integer ping = jdbcTemplate.queryForObject("select 1", Integer.class);
            assertThat(ping).isEqualTo(1);

            release.countDown();

            for (Future<TransferResponse> future : futures) {
                assertThat(future.get(15, TimeUnit.SECONDS).id()).isNotNull();
            }
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void create_afterCommitBeforeComplete_replaysWithoutRemoteOrDuplicate() {
        when(accountServiceClient.getAccountSummary(any(UUID.class))).thenAnswer(invocation -> {
            UUID accountId = invocation.getArgument(0);
            return new AccountSummary(accountId, CUSTOMER, "EUR", "ACTIVE");
        });

        CreateTransferRequest request = new CreateTransferRequest(
                SOURCE, TARGET, new BigDecimal("10.00"), "EUR", "TRX-PARTIAL"
        );
        String key = "partial-commit";

        TransferResponse first = transferService.create(request, customer, key);
        assertThat(first.id()).isNotNull();
        assertThat(transferCount()).isEqualTo(1);

        // Simula un proceso que commiteo la transferencia y murio antes de
        // guardar la respuesta de idempotencia.
        int updated = jdbcTemplate.update("""
                UPDATE idempotency_keys
                   SET status = 'IN_PROGRESS',
                       response_status = NULL,
                       response_body = NULL
                 WHERE customer_id = ?
                   AND idempotency_key = ?
                """, CUSTOMER, key);
        assertThat(updated).isEqualTo(1);

        reset(accountServiceClient);

        TransferResponse replay = transferService.create(request, customer, key);

        assertThat(replay.id()).isEqualTo(first.id());
        verifyNoInteractions(accountServiceClient);
        assertThat(transferCount()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM idempotency_keys
                 WHERE customer_id = ? AND idempotency_key = ?
                """, String.class, CUSTOMER, key)).isEqualTo("COMPLETED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT response_body FROM idempotency_keys
                 WHERE customer_id = ? AND idempotency_key = ?
                """, String.class, CUSTOMER, key)).isNotNull();
    }

    private int transferCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM transfers WHERE customer_id = ?",
                Integer.class,
                CUSTOMER
        );
        return count == null ? 0 : count;
    }
}
