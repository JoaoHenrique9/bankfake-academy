package com.bankfake.statement.service;

import com.bankfake.statement.dto.StatementEntryResponse;
import com.bankfake.statement.event.TransferEvent;
import com.bankfake.statement.model.EntryType;
import com.bankfake.statement.repository.StatementRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StatementService {

    private static final Logger log = LoggerFactory.getLogger(StatementService.class);

    private final StatementRepository repository;

    public StatementService(StatementRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void record(TransferEvent event) {
        if (event == null || !"COMPLETED".equals(event.type())) {
            return;
        }
        int debit = repository.insertIfAbsent(event.eventId(), event.fromAccountId(), EntryType.DEBIT.name(),
                event.amount(), event.transferId(), event.occurredAt());
        int credit = repository.insertIfAbsent(event.eventId(), event.toAccountId(), EntryType.CREDIT.name(),
                event.amount(), event.transferId(), event.occurredAt());
        if (debit + credit == 0) {
            log.info("Evento duplicado ignorado eventId={}", event.eventId());
        }
    }

    @Transactional(readOnly = true)
    public List<StatementEntryResponse> statement(String accountId, int page, int size) {
        return repository.findByAccountIdOrderByOccurredAtDescIdDesc(accountId, PageRequest.of(page, size)).stream()
                .map(StatementEntryResponse::from).toList();
    }
}
