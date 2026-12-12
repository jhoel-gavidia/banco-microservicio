package com.banco.account_service.outbox;

import com.banco.account_service.support.PostgresIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxEventRepositoryIT extends PostgresIntegrationTest {

    @Autowired
    private OutboxEventRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM outbox_events");
    }

    @Test
    void claimPending_respectsAggregateOrder() {
        UUID aggregateId = UUID.randomUUID();
        OutboxEvent first = saveEvent(aggregateId, Instant.now());
        OutboxEvent second = saveEvent(aggregateId, Instant.now());

        List<OutboxEvent> claimed = repository.claimPending(Instant.now(), 10);

        assertThat(claimed).extracting(OutboxEvent::getId)
                .containsExactly(first.getId());
        assertThat(claimed).noneMatch(event -> event.getId().equals(second.getId()));
    }

    @Test
    void claimPending_whenPreviousEventFailed_doesNotSkipToNextEvent() {
        UUID aggregateId = UUID.randomUUID();
        OutboxEvent first = saveEvent(aggregateId, Instant.now());
        saveEvent(aggregateId, Instant.now());

        first.markFailed(Instant.now().plusSeconds(30));
        repository.saveAndFlush(first);

        assertThat(repository.claimPending(Instant.now(), 10)).isEmpty();
    }

    @Test
    void claimPending_whenPreviousEventIsDeadLettered_doesNotPublishNextEvent() {
        UUID aggregateId = UUID.randomUUID();
        OutboxEvent first = saveEvent(aggregateId, Instant.now());
        saveEvent(aggregateId, Instant.now());

        first.markDeadLettered(Instant.now());
        repository.saveAndFlush(first);

        assertThat(repository.claimPending(Instant.now(), 10)).isEmpty();
        assertThat(repository.countPending()).isEqualTo(1);
        assertThat(repository.countDeadLettered()).isEqualTo(1);
    }

    @Test
    void claimPending_afterPreviousEventIsPublished_returnsNextEvent() {
        UUID aggregateId = UUID.randomUUID();
        OutboxEvent first = saveEvent(aggregateId, Instant.now());
        OutboxEvent second = saveEvent(aggregateId, Instant.now());

        first.markPublished(Instant.now());
        repository.saveAndFlush(first);

        assertThat(repository.claimPending(Instant.now(), 10))
                .extracting(OutboxEvent::getId)
                .containsExactly(second.getId());
    }

    @Test
    void twoWorkersClaimingAtTheSameTime_neverReceiveTheSameEvent() throws Exception {
        saveEvent(UUID.randomUUID(), Instant.now());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch firstClaimed = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        AtomicReference<List<OutboxEvent>> firstResult = new AtomicReference<>();

        try {
            Future<?> firstWorker = executor.submit(() -> transaction.executeWithoutResult(status -> {
                firstResult.set(repository.claimPending(Instant.now(), 10));
                firstClaimed.countDown();
                await(releaseFirst);
            }));

            assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).isTrue();
            List<OutboxEvent> secondResult = transaction.execute(
                    status -> repository.claimPending(Instant.now(), 10)
            );

            releaseFirst.countDown();
            firstWorker.get(10, TimeUnit.SECONDS);

            assertThat(firstResult.get()).hasSize(1);
            assertThat(secondResult).isEmpty();
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void purge_deletesPublishedAndDeadLetteredEventsOlderThanPolicy() {
        Instant now = Instant.now();
        OutboxEvent oldPublished = saveEvent(UUID.randomUUID(), now.minus(Duration.ofDays(10)));
        oldPublished.markPublished(now.minus(Duration.ofDays(8)));
        repository.saveAndFlush(oldPublished);

        OutboxEvent oldDeadLettered = saveEvent(UUID.randomUUID(), now.minus(Duration.ofDays(40)));
        oldDeadLettered.markDeadLettered(now.minus(Duration.ofDays(31)));
        repository.saveAndFlush(oldDeadLettered);

        OutboxEvent recentPublished = saveEvent(UUID.randomUUID(), now);
        recentPublished.markPublished(now);
        repository.saveAndFlush(recentPublished);

        OutboxEvent stillPending = saveEvent(UUID.randomUUID(), now);

        int deleted = repository.purge(
                now.minus(Duration.ofDays(7)),
                now.minus(Duration.ofDays(30)),
                100
        );

        assertThat(deleted).isEqualTo(2);
        assertThat(repository.findById(oldPublished.getId())).isEmpty();
        assertThat(repository.findById(oldDeadLettered.getId())).isEmpty();
        assertThat(repository.findById(recentPublished.getId())).isPresent();
        assertThat(repository.findById(stillPending.getId())).isPresent();
    }

    private OutboxEvent saveEvent(UUID aggregateId, Instant occurredAt) {
        UUID eventId = UUID.randomUUID();
        DomainEvent event = new DomainEvent() {
            @Override
            public UUID eventId() {
                return eventId;
            }

            @Override
            public UUID aggregateId() {
                return aggregateId;
            }

            @Override
            public String eventType() {
                return "ACCOUNT_MOVEMENT_RECORDED";
            }

            @Override
            public Instant occurredAt() {
                return occurredAt;
            }

            @Override
            public String correlationId() {
                return "corr-it";
            }
        };
        return repository.saveAndFlush(OutboxEvent.from(event, "ACCOUNT", "{\"eventType\":\"X\"}"));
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
