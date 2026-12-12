-- Claim/lease de transfers para que varias instancias del orquestador puedan
-- trabajar sin reclamar la misma saga. El trabajador que gana el SKIP LOCKED
-- renueva lease_until; si muere, la lease expira y otra instancia la reclama.
ALTER TABLE transfers ADD COLUMN lease_owner VARCHAR(100);
ALTER TABLE transfers ADD COLUMN lease_until TIMESTAMPTZ;

-- Cubre el filtro de la consulta de claim: estados procesables, reintento
-- vencido y lease libre/vencida.
CREATE INDEX idx_transfers_claimable
    ON transfers (status, next_attempt_at, lease_until);
