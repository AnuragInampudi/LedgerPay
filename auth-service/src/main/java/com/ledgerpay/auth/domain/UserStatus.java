package com.ledgerpay.auth.domain;

/** Whether a user may log in. */
public enum UserStatus {
    /** Normal account. */
    ACTIVE,
    /** Too many wrong passwords; ends by itself at LOCKED_UNTIL or when an administrator unlocks. */
    LOCKED,
    /** Switched off by an administrator; never ends by itself. */
    DISABLED
}
