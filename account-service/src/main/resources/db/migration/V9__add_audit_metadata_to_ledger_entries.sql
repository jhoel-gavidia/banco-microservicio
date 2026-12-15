-- Auditoria de movimientos: actor/correlacion/origen para investigacion.
ALTER TABLE ledger_entries
    ADD COLUMN actor_id UUID,
    ADD COLUMN actor_type VARCHAR(20),
    ADD COLUMN correlation_id VARCHAR(128),
    ADD COLUMN source VARCHAR(20);

CREATE INDEX idx_ledger_entries_actor_created
    ON ledger_entries (actor_id, created_at DESC);

CREATE INDEX idx_ledger_entries_correlation
    ON ledger_entries (correlation_id);
