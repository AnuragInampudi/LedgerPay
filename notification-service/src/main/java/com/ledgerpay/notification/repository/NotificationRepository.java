package com.ledgerpay.notification.repository;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.ledgerpay.notification.domain.Notification;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Page<Notification> findByUserId(UUID userId, Pageable pageable);

    Page<Notification> findByStatus(Notification.Status status, Pageable pageable);

    long countByEventId(UUID eventId);
}
