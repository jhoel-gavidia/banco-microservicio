package com.banco.account_service.ledger;

import com.banco.account_service.account.Account;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "ledger_entries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 6)
    private LedgerEntryType type;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "balance_after", nullable = false, precision = 19, scale = 4)
    private BigDecimal balanceAfter;

    @Column(name = "reference", nullable = false, length = 100)
    private String reference;

    @Column(name = "user_reference", length = 100)
    private String userReference;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_type", length = 20)
    private String actorType;

    @Column(name = "correlation_id", length = 128)
    private String correlationId;

    @Column(name = "source", length = 20)
    private String source;

    @org.hibernate.annotations.Generated(
            event = org.hibernate.generator.EventType.INSERT
    )
    @Column(
            name = "entry_seq",
            nullable = false,
            updatable = false,
            insertable = false
    )
    private Long entrySeq;

    @org.hibernate.annotations.Generated(
            event = org.hibernate.generator.EventType.INSERT
    )
    @Column(
            name = "created_at",
            nullable = false,
            updatable = false,
            insertable = false
    )
    private Instant createdAt;

    private LedgerEntry(
            Account account,
            LedgerEntryType type,
            BigDecimal amount,
            BigDecimal balanceAfter,
            String reference,
            String userReference,
            UUID actorId,
            String actorType,
            String correlationId,
            String source
    ) {
        this.account = Objects.requireNonNull(account, "Account is required");
        this.type = Objects.requireNonNull(type, "Type is required");
        this.amount = Objects.requireNonNull(amount, "Amount is required");
        this.balanceAfter = Objects.requireNonNull(balanceAfter, "Balance after is required");
        this.reference = Objects.requireNonNull(reference, "Reference is required");
        this.userReference = userReference;
        this.actorId = actorId;
        this.actorType = actorType;
        this.correlationId = correlationId;
        this.source = source;

        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be greater than zero");
        }
        if (reference.isBlank() || reference.length() > 100) {
            throw new IllegalArgumentException("Invalid reference");
        }
        if (userReference != null && (userReference.isBlank() || userReference.length() > 100)) {
            throw new IllegalArgumentException("Invalid user reference");
        }
    }

    public static LedgerEntry credit(
            Account account,
            BigDecimal amount,
            BigDecimal balanceAfter,
            String reference,
            String userReference,
            UUID actorId,
            String actorType,
            String correlationId,
            String source
    ) {
        return new LedgerEntry(
                account, LedgerEntryType.CREDIT, amount, balanceAfter, reference, userReference,
                actorId, actorType, correlationId, source
        );
    }

    public static LedgerEntry debit(
            Account account,
            BigDecimal amount,
            BigDecimal balanceAfter,
            String reference,
            String userReference,
            UUID actorId,
            String actorType,
            String correlationId,
            String source
    ) {
        return new LedgerEntry(
                account, LedgerEntryType.DEBIT, amount, balanceAfter, reference, userReference,
                actorId, actorType, correlationId, source
        );
    }
}
