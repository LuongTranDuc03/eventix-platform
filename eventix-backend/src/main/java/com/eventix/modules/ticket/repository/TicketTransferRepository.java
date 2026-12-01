package com.eventix.modules.ticket.repository;

import com.eventix.modules.ticket.entity.TicketTransfer;
import com.eventix.modules.ticket.entity.TransferStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface TicketTransferRepository extends JpaRepository<TicketTransfer, Long> {

    boolean existsByTicketIdAndStatus(Long ticketId, TransferStatus status);

    List<TicketTransfer> findByToUserIdOrderByCreatedAtDesc(Long toUserId);

    List<TicketTransfer> findByToUserIdAndStatusOrderByCreatedAtDesc(Long toUserId, TransferStatus status);

    List<TicketTransfer> findByFromUserIdOrderByCreatedAtDesc(Long fromUserId);

    List<TicketTransfer> findByFromUserIdAndStatusOrderByCreatedAtDesc(Long fromUserId, TransferStatus status);

    List<TicketTransfer> findByStatusAndExpiresAtBefore(TransferStatus status, Instant time);

    @Query("""
            SELECT COUNT(tt) FROM TicketTransfer tt
            JOIN Ticket t ON tt.ticketId = t.id
            JOIN Zone z ON t.zoneId = z.id
            WHERE tt.toUserId = :toUserId
              AND z.event.id = :eventId
              AND tt.status = com.eventix.modules.ticket.entity.TransferStatus.PENDING
            """)
    long countPendingIncomingByUserAndEvent(@Param("toUserId") Long toUserId, @Param("eventId") Long eventId);

    @Query("""
            SELECT COUNT(tt) FROM TicketTransfer tt
            JOIN Ticket t ON tt.ticketId = t.id
            JOIN Zone z ON t.zoneId = z.id
            WHERE tt.toUserId = :toUserId
              AND z.event.id = :eventId
              AND tt.status = com.eventix.modules.ticket.entity.TransferStatus.PENDING
              AND tt.id <> :excludeTransferId
            """)
    long countOtherPendingIncomingByUserAndEvent(
            @Param("toUserId") Long toUserId,
            @Param("eventId") Long eventId,
            @Param("excludeTransferId") Long excludeTransferId);
}

