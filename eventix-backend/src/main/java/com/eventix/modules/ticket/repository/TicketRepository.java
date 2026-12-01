package com.eventix.modules.ticket.repository;

import com.eventix.modules.ticket.entity.Ticket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TicketRepository extends JpaRepository<Ticket, Long> {
    Optional<Ticket> findByTicketCode(String ticketCode);

    List<Ticket> findByOrderId(Long orderId);

    List<Ticket> findByUserId(Long userId);

    boolean existsByOrderId(Long orderId);

    boolean existsByUserId(Long userId);

    boolean existsByTicketCode(String ticketCode);

    @Query("""
            SELECT COUNT(t) FROM Ticket t
            JOIN Zone z ON t.zoneId = z.id
            WHERE t.userId = :userId
              AND z.event.id = :eventId
              AND t.status <> com.eventix.modules.ticket.entity.TicketStatus.REVOKED
            """)
    long countActiveTicketsByUserAndEvent(@Param("userId") Long userId, @Param("eventId") Long eventId);
}