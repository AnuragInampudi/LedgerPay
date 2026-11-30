package com.ledgerpay.payment.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import com.ledgerpay.payment.messaging.OutboxEvent;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /** Step 1 of publishing: the IDs of the oldest events in a status. Plain read, no locks. */
    @Query("select e.id from OutboxEvent e where e.status = :status order by e.createdAt, e.id")
    List<Long> findOldestIds(@Param("status") OutboxEvent.Status status, Pageable limit);

    /**
     * Step 2: lock those rows for this transaction with
     * {@code SELECT ... FOR UPDATE SKIP LOCKED}.
     *
     * <ul>
     *   <li>{@code FOR UPDATE} - nobody else may change or lock these rows until we commit.</li>
     *   <li>{@code SKIP LOCKED} (lock timeout {@code -2} in JPA) - rows another transaction
     *       already locked are left out instead of waited for. If two publishers run at the same
     *       time, each gets its own events and neither blocks nor sends a duplicate.</li>
     * </ul>
     *
     * The status is checked again because an event may have been published between step 1 and step 2.
     * (Two steps are needed on Oracle: FOR UPDATE cannot be combined with FETCH FIRST n ROWS.)
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select e from OutboxEvent e where e.id in :ids and e.status = :status")
    List<OutboxEvent> lockByIdsSkippingLocked(@Param("ids") Collection<Long> ids,
                                             @Param("status") OutboxEvent.Status status);

    long countByStatus(OutboxEvent.Status status);
}
