package com.ledgerpay.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ledgerpay.notification.domain.UserContact;

public interface UserContactRepository extends JpaRepository<UserContact, String> {
}
