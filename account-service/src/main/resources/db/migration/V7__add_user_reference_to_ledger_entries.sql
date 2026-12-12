-- La referencia del ledger pasa a ser tecnica para los movimientos generados
-- por transfer-service. La referencia que eligio el usuario se conserva aparte
-- para no romper la API ni los eventos existentes.
ALTER TABLE ledger_entries ADD COLUMN user_reference VARCHAR(100);

-- Los asientos historicos guardaban la referencia de usuario en `reference`.
-- El trigger de inmutabilidad bloquea cualquier UPDATE, asi que se desactiva
-- solo para rellenar la nueva columna. Flyway ejecuta esta migracion dentro de
-- una transaccion: si algo falla, el trigger vuelve a quedar habilitado.
ALTER TABLE ledger_entries DISABLE TRIGGER trg_ledger_immutable;
UPDATE ledger_entries SET user_reference = reference WHERE user_reference IS NULL;
ALTER TABLE ledger_entries ENABLE TRIGGER trg_ledger_immutable;
