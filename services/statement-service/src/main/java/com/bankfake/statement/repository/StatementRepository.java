package com.bankfake.statement.repository;

import com.bankfake.statement.model.StatementEntry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StatementRepository extends JpaRepository<StatementEntry, Long> {

    List<StatementEntry> findByAccountIdOrderByOccurredAtDescIdDesc(String accountId);

    List<StatementEntry> findByAccountIdOrderByOccurredAtDescIdDesc(String accountId, Pageable pageable);

    /** Idempotente: retorna 0 quando (event_id, entry_type) já existe. */
    @Modifying
    @Query(value = """
            INSERT INTO statement_entries (event_id, account_id, entry_type, amount, transfer_id, occurred_at)
            VALUES (:eventId, :accountId, :entryType, :amount, :transferId, :occurredAt)
            ON CONFLICT (event_id, entry_type) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("eventId") String eventId, @Param("accountId") String accountId,
            @Param("entryType") String entryType, @Param("amount") BigDecimal amount,
            @Param("transferId") String transferId, @Param("occurredAt") Instant occurredAt);
}
