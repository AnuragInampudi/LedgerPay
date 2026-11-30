package com.ledgerpay.auth.domain;

/** What a user is allowed to do. Travels in the JWT "roles" claim and becomes ROLE_CUSTOMER / ROLE_ADMIN. */
public enum Role {
    CUSTOMER,
    ADMIN
}
