package com.banco.account_service.ledger.repository;

import com.banco.account_service.ledger.LedgerEntry;
import com.banco.account_service.ledger.LedgerEntryType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    Page<LedgerEntry> findByAccountId(UUID accountId, Pageable pageable);

    boolean existsByAccountIdAndReferenceAndType(
            UUID accountId,
            String reference,
            LedgerEntryType type
    );
}
