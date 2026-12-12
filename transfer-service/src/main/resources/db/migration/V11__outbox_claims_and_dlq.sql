-- Claim con lease y estado DLQ separado de publicado. Permite que varias
-- instancias reclamen lotes distintos sin publicar dos veces y sin bloquearse
-- entre si; el evento que falla queda en la DLQ sin fingir que se publico.
ALTER TABLE outbox_events ADD COLUMN claimed_by VARCHAR(100);
ALTER TABLE outbox_events ADD COLUMN claimed_until TIMESTAMPTZ;
ALTER TABLE outbox_events ADD COLUMN dead_lettered_at TIMESTAMPTZ;

-- Claim de pendientes: solo eventos no publicados ni dead-lettered, con
-- reintento vencido y sin lease vigente.
CREATE INDEX idx_outbox_claimable
    ON outbox_events (next_attempt_at, sequence_no)
    WHERE published_at IS NULL AND dead_lettered_at IS NULL;

-- Orden por agregado: permite detectar un evento anterior sin publicar.
CREATE INDEX idx_outbox_aggregate_unpublished
    ON outbox_events (aggregate_id, sequence_no)
    WHERE published_at IS NULL;

-- Retencion: purga de publicados y dead-lettered antiguos.
CREATE INDEX idx_outbox_published_at
    ON outbox_events (published_at)
    WHERE published_at IS NOT NULL;

CREATE INDEX idx_outbox_dead_lettered_at
    ON outbox_events (dead_lettered_at)
    WHERE dead_lettered_at IS NOT NULL;
