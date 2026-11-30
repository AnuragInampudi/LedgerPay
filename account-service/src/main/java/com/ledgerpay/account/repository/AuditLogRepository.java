package com.ledgerpay.account.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ledgerpay.account.domain.AuditLogEntry;

public interface AuditLogRepository extends JpaRepository<AuditLogEntry, Long> {

    List<AuditLogEntry> findByEntityTypeAndEntityIdOrderByCreatedAtDescIdDesc(String entityType, String entityId);
}
