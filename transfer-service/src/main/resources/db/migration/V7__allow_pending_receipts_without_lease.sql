-- Un comprobante PENDING puede no tener lease: es el estado "reclamable" por
-- ReceiptReconciler. El lease solo existe mientras un worker lo procesa; al
-- reprogramar un reintento (reschedule) o liberar un lease ambiguo hay que
-- limpiarlo para que la fila vuelva a ser elegible. La constraint original
-- lo impedia y rompia cualquier reintento con una violacion de CHECK.
ALTER TABLE transfer_receipts
    DROP CONSTRAINT ck_transfer_receipts_pending_requires_lease;
