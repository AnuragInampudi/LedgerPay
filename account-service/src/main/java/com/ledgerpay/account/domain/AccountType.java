package com.ledgerpay.account.domain;

/** What kind of account this is. An enum with behaviour: the type itself knows whether it is a system account. */
public enum AccountType {
    CHECKING(false),
    SAVINGS(false),
    /** Internal account that is the source of sandbox deposits. One per currency. May go negative. */
    SYSTEM_FUNDING(true);

    private final boolean system;

    AccountType(boolean system) {
        this.system = system;
    }

    public boolean isSystem() {
        return system;
    }
}
