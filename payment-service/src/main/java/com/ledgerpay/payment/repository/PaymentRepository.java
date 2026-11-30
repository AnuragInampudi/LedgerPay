package com.ledgerpay.payment.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.ledgerpay.payment.domain.Payment;
import com.ledgerpay.payment.domain.PaymentStatus;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByPublicId(UUID publicId);

    /**
     * What a customer has sent (or may have sent) since {@code since} in one currency.
     * {@code coalesce} turns "no rows" (SQL sum = NULL) into 0.
     */
    @Query("""
            select coalesce(sum(p.amount), 0) from Payment p
            where p.payerUserId = :payer and p.currency = :currency
              and p.status in :statuses and p.createdAt >= :since
            """)
    BigDecimal sumAmountSince(@Param("payer") UUID payer, @Param("currency") String currency,
                              @Param("statuses") Collection<PaymentStatus> statuses, @Param("since") Instant since);

    // Two "derived queries": Spring Data builds the SQL from the method name.
    //   findBy  PayerUserId  And  CreatedAtGreaterThanEqual  And  CreatedAtLessThan
    // One with the optional status filter, one without. With more filters this would become a
    // Spring Data Specification; for a single optional filter two explicit methods are clearer.

    Page<Payment> findByPayerUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
            UUID payerUserId, Instant from, Instant to, Pageable pageable);

    Page<Payment> findByPayerUserIdAndStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
            UUID payerUserId, PaymentStatus status, Instant from, Instant to, Pageable pageable);

    /** IDs of payments the verification job should look at now. Served by the (STATUS, NEXT_VERIFICATION_AT) index. */
    @Query("""
            select p.id from Payment p
            where p.status = com.ledgerpay.payment.domain.PaymentStatus.PENDING_VERIFICATION
              and p.nextVerificationAt <= :now
            order by p.nextVerificationAt
            """)
    List<Long> findDueForVerification(@Param("now") Instant now, Pageable limit);
}
