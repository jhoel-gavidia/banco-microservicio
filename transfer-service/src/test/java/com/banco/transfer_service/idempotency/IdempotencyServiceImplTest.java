package com.banco.transfer_service.idempotency;

import com.banco.transfer_service.idempotency.exception.IdempotencyKeyInProgressException;
import com.banco.transfer_service.idempotency.exception.IdempotencyKeyReusedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceImplTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID TRANSFER = UUID.randomUUID();
    private static final String KEY = "idem-1";
    private static final String HASH = "a".repeat(64);
    private static final String OTHER_HASH = "b".repeat(64);

    @Mock
    private IdempotencyKeyRepository repository;

    private IdempotencyServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new IdempotencyServiceImpl(repository);
    }

    @Test
    void findReplay_whenAbsent_returnsEmpty() {
        when(repository.findById(id())).thenReturn(Optional.empty());

        assertThat(service.findReplay(CUSTOMER, KEY, HASH)).isEmpty();
    }

    @Test
    void findReplay_whenCompleted_returnsStoredResponse() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        stored.complete(201, "{\"id\":\"x\"}");
        when(repository.findById(id())).thenReturn(Optional.of(stored));

        IdempotencyService.Replay replay = service.findReplay(CUSTOMER, KEY, HASH).orElseThrow();

        assertThat(replay.completed()).isTrue();
        assertThat(replay.response().status()).isEqualTo(201);
        assertThat(replay.response().body()).isEqualTo("{\"id\":\"x\"}");
    }

    @Test
    void findReplay_whenTransferWasCommitted_returnsTransferId() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        stored.attach(TRANSFER);
        when(repository.findById(id())).thenReturn(Optional.of(stored));

        IdempotencyService.Replay replay = service.findReplay(CUSTOMER, KEY, HASH).orElseThrow();

        assertThat(replay.completed()).isFalse();
        assertThat(replay.transferId()).isEqualTo(TRANSFER);
    }

    @Test
    void findReplay_whenHashDiffers_throwsReused() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        when(repository.findById(id())).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.findReplay(CUSTOMER, KEY, OTHER_HASH))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void findReplay_whenInProgressWithoutTransfer_throwsInProgress() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        when(repository.findById(id())).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.findReplay(CUSTOMER, KEY, HASH))
                .isInstanceOf(IdempotencyKeyInProgressException.class);
    }

    @Test
    void reserve_whenAbsent_insertsAndReturnsEmpty() {
        when(repository.insertIfAbsent(CUSTOMER, KEY, HASH)).thenReturn(1);

        assertThat(service.reserve(CUSTOMER, KEY, HASH)).isEmpty();

        verify(repository, never()).findByIdForUpdate(any());
    }

    @Test
    void reserve_whenCompleted_returnsStoredResponse() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        stored.complete(201, "body");
        when(repository.insertIfAbsent(CUSTOMER, KEY, HASH)).thenReturn(0);
        when(repository.findByIdForUpdate(id())).thenReturn(Optional.of(stored));

        IdempotencyService.Replay replay = service.reserve(CUSTOMER, KEY, HASH).orElseThrow();

        assertThat(replay.completed()).isTrue();
        assertThat(replay.response().body()).isEqualTo("body");
    }

    @Test
    void reserve_whenInProgressWithTransfer_returnsReplay() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        stored.attach(TRANSFER);
        when(repository.insertIfAbsent(CUSTOMER, KEY, HASH)).thenReturn(0);
        when(repository.findByIdForUpdate(id())).thenReturn(Optional.of(stored));

        IdempotencyService.Replay replay = service.reserve(CUSTOMER, KEY, HASH).orElseThrow();

        assertThat(replay.transferId()).isEqualTo(TRANSFER);
    }

    @Test
    void reserve_whenInProgressWithoutTransfer_adoptsUnderLock() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        when(repository.insertIfAbsent(CUSTOMER, KEY, HASH)).thenReturn(0);
        when(repository.findByIdForUpdate(id())).thenReturn(Optional.of(stored));

        assertThat(service.reserve(CUSTOMER, KEY, HASH)).isEmpty();
    }

    @Test
    void reserve_whenHashDiffers_throwsReused() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        when(repository.insertIfAbsent(CUSTOMER, KEY, OTHER_HASH)).thenReturn(0);
        when(repository.findByIdForUpdate(id())).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.reserve(CUSTOMER, KEY, OTHER_HASH))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void attach_linksTransferAndSaves() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        when(repository.findByIdForUpdate(id())).thenReturn(Optional.of(stored));

        service.attach(CUSTOMER, KEY, TRANSFER);

        assertThat(stored.getTransferId()).isEqualTo(TRANSFER);
        verify(repository).save(stored);
    }

    @Test
    void complete_marksCompletedAndSaves() {
        IdempotencyKey stored = IdempotencyKey.start(CUSTOMER, KEY, HASH);
        when(repository.findById(id())).thenReturn(Optional.of(stored));

        service.complete(CUSTOMER, KEY, 201, "body");

        assertThat(stored.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
        assertThat(stored.getResponseStatus()).isEqualTo(201);
        assertThat(stored.getResponseBody()).isEqualTo("body");
        verify(repository).save(stored);
    }

    @Test
    void validatesKeyAndHash() {
        assertThatThrownBy(() -> service.findReplay(CUSTOMER, " ", HASH))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Idempotency-Key");
        assertThatThrownBy(() -> service.findReplay(CUSTOMER, KEY, "short"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("request hash");
    }

    private IdempotencyKeyId id() {
        return new IdempotencyKeyId(CUSTOMER, KEY);
    }
}
