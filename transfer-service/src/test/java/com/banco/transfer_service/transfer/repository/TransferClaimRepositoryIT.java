package com.banco.transfer_service.transfer.repository;

import com.banco.transfer_service.support.PostgresIntegrationTest;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TransferClaimRepositoryIT extends PostgresIntegrationTest {

    private static final List<String> CLAIMABLE = List.of("PENDING");

    @Autowired
    private TransferRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final List<UUID> created = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (UUID id : created) {
            jdbcTemplate.update("DELETE FROM transfers WHERE id = ?", id);
        }
        created.clear();
    }

    @Test
    void twoWorkersClaimingAtTheSameTime_neverReceiveTheSameTransfer() throws Exception {
        Transfer transfer = saveTransfer();
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch firstClaimed = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicReference<List<UUID>> firstResult = new AtomicReference<>();

        try {
            Future<?> firstWorker = executor.submit(() -> transaction.executeWithoutResult(status -> {
                Instant now = Instant.now();
                List<UUID> ids = repository.findClaimableIds(CLAIMABLE, now, 10);
                if (!ids.isEmpty()) {
                    repository.claim(ids, "worker-a", now.plusSeconds(30));
                }
                firstResult.set(ids);
                firstClaimed.countDown();
                await(releaseFirst);
            }));

            assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).isTrue();
            List<UUID> secondResult = transaction.execute(status ->
                    repository.findClaimableIds(CLAIMABLE, Instant.now(), 10)
            );

            releaseFirst.countDown();
            firstWorker.get(10, TimeUnit.SECONDS);

            assertThat(firstResult.get()).containsExactly(transfer.getId());
            assertThat(secondResult).doesNotContain(transfer.getId());
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void claimableIds_ignoresTransfersWithAnActiveLease() {
        Transfer transfer = saveTransfer();
        repository.claim(List.of(transfer.getId()), "worker-a", Instant.now().plusSeconds(30));

        assertThat(repository.findClaimableIds(CLAIMABLE, Instant.now(), 10))
                .doesNotContain(transfer.getId());
    }

    @Test
    void claimableIds_reclaimsTransfersWhoseLeaseExpired() {
        Transfer transfer = saveTransfer();
        repository.claim(
                List.of(transfer.getId()),
                "worker-a",
                Instant.now().minus(Duration.ofSeconds(1))
        );

        assertThat(repository.findClaimableIds(CLAIMABLE, Instant.now(), 10))
                .contains(transfer.getId());
    }

    @Test
    void releaseLease_onlyReleasesTheCurrentOwner() {
        Transfer transfer = saveTransfer();
        repository.claim(List.of(transfer.getId()), "worker-a", Instant.now().plusSeconds(30));

        assertThat(repository.releaseLease(transfer.getId(), "worker-b")).isZero();
        assertThat(load(transfer.getId()).getLeaseOwner()).isEqualTo("worker-a");

        assertThat(repository.releaseLease(transfer.getId(), "worker-a")).isEqualTo(1);
        Transfer released = load(transfer.getId());
        assertThat(released.getLeaseOwner()).isNull();
        assertThat(released.getLeaseUntil()).isNull();
    }

    private Transfer saveTransfer() {
        Transfer transfer = Transfer.initiate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Money.of(new BigDecimal("10.00"), "EUR"),
                "TRX-IT",
                "corr-it"
        );
        Transfer saved = repository.saveAndFlush(transfer);
        created.add(saved.getId());
        return saved;
    }

    private Transfer load(UUID id) {
        return repository.findById(id).orElseThrow();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for latch");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for latch", ex);
        }
    }
}
