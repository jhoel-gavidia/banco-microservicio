package com.banco.transfer_service.idempotency;

import com.banco.transfer_service.idempotency.exception.IdempotencyKeyInProgressException;
import com.banco.transfer_service.idempotency.exception.IdempotencyKeyReusedException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class IdempotencyServiceImpl implements IdempotencyService {

    private final IdempotencyKeyRepository repository;

    @Override
    public Optional<Replay> findReplay(UUID customerId, String key, String requestHash) {
        validate(key, requestHash);

        return repository.findById(new IdempotencyKeyId(customerId, key))
                .flatMap(existing -> replayOf(existing, key, requestHash, false));
    }

    @Override
    public Optional<Replay> reserve(UUID customerId, String key, String requestHash) {
        validate(key, requestHash);

        // INSERT ... ON CONFLICT DO NOTHING evita dejar la transaccion en estado
        // aborted y serializa a los rivales que usan la misma clave.
        int inserted = repository.insertIfAbsent(customerId, key, requestHash);
        if (inserted > 0) {
            return Optional.empty();
        }

        IdempotencyKey existing = repository.findByIdForUpdate(new IdempotencyKeyId(customerId, key))
                .orElseThrow(() -> new IllegalStateException(
                        "Idempotency key disappeared while reserving: " + key
                ));

        // Si la fila quedo IN_PROGRESS sin transferencia, la reserva anterior
        // nunca llego a commitear una transferencia: este llamador puede
        // adoptarla. El lock serializa a los posibles rivales.
        return replayOf(existing, key, requestHash, true);
    }

    @Override
    public void attach(UUID customerId, String key, UUID transferId) {
        if (transferId == null) {
            throw new IllegalArgumentException("Transfer ID is required");
        }

        IdempotencyKey existing = repository.findByIdForUpdate(new IdempotencyKeyId(customerId, key))
                .orElseThrow(() -> new IllegalStateException(
                        "Idempotency key not found: " + key
                ));

        existing.attach(transferId);
        repository.save(existing);
    }

    @Override
    public void complete(UUID customerId, String key, int status, String body) {
        IdempotencyKey stored = repository.findById(new IdempotencyKeyId(customerId, key))
                .orElseThrow(() -> new IllegalStateException("Idempotency key not found: " + key));

        stored.complete(status, body);
        repository.save(stored);
    }

    private Optional<Replay> replayOf(
            IdempotencyKey existing,
            String key,
            String requestHash,
            boolean allowAdopt
    ) {
        if (!existing.matches(requestHash)) {
            throw new IdempotencyKeyReusedException(key);
        }

        if (existing.getStatus() == IdempotencyStatus.COMPLETED) {
            return Optional.of(new Replay(
                    new StoredResponse(existing.getResponseStatus(), existing.getResponseBody()),
                    existing.getTransferId()
            ));
        }

        if (existing.getTransferId() != null) {
            return Optional.of(new Replay(null, existing.getTransferId()));
        }

        if (allowAdopt) {
            return Optional.empty();
        }

        throw new IdempotencyKeyInProgressException(key);
    }

    private void validate(String key, String requestHash) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new IllegalArgumentException("Idempotency-Key must be between 1 and 100 characters");
        }
        if (requestHash == null || requestHash.length() != 64) {
            throw new IllegalArgumentException("Invalid request hash");
        }
    }
}
