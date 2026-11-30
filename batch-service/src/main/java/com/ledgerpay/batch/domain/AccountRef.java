package com.ledgerpay.batch.domain;

/**
 * The few facts about an account that the statement job needs.
 *
 * @param id       the database ID (used to find the ledger entries)
 * @param publicId the UUID known outside the database
 */
public record AccountRef(long id, String publicId, String accountNumber, String ownerUserId, String currency) {
}
