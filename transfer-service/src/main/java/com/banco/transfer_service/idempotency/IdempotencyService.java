package com.banco.transfer_service.idempotency;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyService {

    record StoredResponse(int status, String body) {
    }

    /**
     * Resultado de una clave ya registrada.
     *
     * <p>{@code response != null}: la peticion original termino y se puede
     * reenviar tal cual. {@code response == null} y {@code transferId != null}:
     * la transferencia quedo commiteada, pero la clave no llego a completarse;
     * hay que reconstruir la respuesta desde la transferencia.</p>
     */
    record Replay(StoredResponse response, UUID transferId) {

        public boolean completed() {
            return response != null;
        }
    }

    /**
     * Lectura rapida fuera de transaccion. Devuelve el replay si la clave ya
     * existe; lanza 409 si el hash no coincide o si hay una reserva en curso.
     */
    Optional<Replay> findReplay(UUID customerId, String key, String requestHash);

    /**
     * Reserva la clave dentro de la transaccion corta. Devuelve vacio cuando el
     * llamador gano la reserva; devuelve un replay cuando otra peticion ya la
     * habia registrado.
     */
    Optional<Replay> reserve(UUID customerId, String key, String requestHash);

    void attach(UUID customerId, String key, UUID transferId);

    void complete(UUID customerId, String key, int status, String body);
}
