package com.ledgerpay.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ledgerpay.notification.domain.ProcessedMessage;

public interface ProcessedMessageRepository extends JpaRepository<ProcessedMessage, String> {
}
