package com.bankfake.notification.repository;

import com.bankfake.notification.model.Notification;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    List<Notification> findByAccountIdOrderByCreatedAtDescIdDesc(String accountId);

    List<Notification> findByAccountIdOrderByCreatedAtDescIdDesc(String accountId, Pageable pageable);

    /** Idempotente: retorna 0 quando event_id já existe. */
    @Modifying
    @Query(value = """
            INSERT INTO notifications (event_id, account_id, type, message, created_at)
            VALUES (:eventId, :accountId, :type, :message, now())
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("eventId") String eventId, @Param("accountId") String accountId,
            @Param("type") String type, @Param("message") String message);
}
