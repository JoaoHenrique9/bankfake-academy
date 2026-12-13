package com.bankfake.transfer.service;

import com.bankfake.common.NotFoundException;
import com.bankfake.transfer.dto.TransferResponse;
import com.bankfake.transfer.repository.TransferRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferService {

    private final TransferRepository repository;

    public TransferService(TransferRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public TransferResponse find(UUID id) {
        return repository.findById(id)
                .map(TransferResponse::from)
                .orElseThrow(() -> new NotFoundException("Transferência não encontrada: " + id));
    }
}
