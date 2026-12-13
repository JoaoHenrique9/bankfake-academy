package com.bankfake.notification.service;

import com.bankfake.notification.dto.NotificationResponse;
import com.bankfake.notification.repository.NotificationRepository;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    private final NotificationRepository repository;

    public NotificationService(NotificationRepository repository) {
        this.repository = repository;
    }

    /** Mais recentes primeiro; conta sem notificações → lista vazia. */
    @Transactional(readOnly = true)
    public List<NotificationResponse> list(String accountId, int page, int size) {
        return repository.findByAccountIdOrderByCreatedAtDescIdDesc(accountId, PageRequest.of(page, size)).stream()
                .map(NotificationResponse::from).toList();
    }
}
