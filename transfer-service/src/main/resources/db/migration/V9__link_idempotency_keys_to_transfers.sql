-- La creacion de una transferencia reserva la Idempotency-Key en la misma
-- transaccion corta que inserta la transferencia y el evento de outbox. Para
-- que un reintento pueda reconstruir la respuesta si el proceso muere entre el
-- commit y el complete, la clave guarda el id de la transferencia creada.
ALTER TABLE idempotency_keys ADD COLUMN transfer_id UUID;

-- Una clave no puede apuntar a mas de una transferencia. El indice parcial
-- ignora las filas historicas que aun no tienen transfer_id.
CREATE UNIQUE INDEX ux_idempotency_keys_transfer_id
    ON idempotency_keys (transfer_id)
    WHERE transfer_id IS NOT NULL;
