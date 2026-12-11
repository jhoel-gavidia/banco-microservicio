-- La saga necesita distinguir los reintentos de una compensacion y frenar los
-- que se quedan atascados. Se agrega un contador de intentos por etapa y el
-- estado terminal MANUAL_REVIEW, al que se deriva un caso ambiguo o agotado en
-- lugar de dejarlo en un loop infinito de compensacion.
ALTER TABLE transfers ADD COLUMN attempts INT NOT NULL DEFAULT 0;

ALTER TABLE transfers DROP CONSTRAINT ck_transfers_status;
ALTER TABLE transfers ADD CONSTRAINT ck_transfers_status CHECK (status IN (
    'PENDING', 'DEBITED', 'COMPLETING', 'COMPENSATING',
    'COMPLETED', 'COMPENSATED', 'FAILED', 'MANUAL_REVIEW'
));

-- Para medir cuantas compensaciones llevan demasiado tiempo sin resolver.
CREATE INDEX idx_transfers_status_updated ON transfers (status, updated_at);
