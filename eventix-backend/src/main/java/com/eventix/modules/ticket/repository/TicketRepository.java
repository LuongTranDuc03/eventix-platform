package com.eventix.modules.ticket.repository;

import com.eventix.modules.ticket.entity.Ticket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TicketRepository extends JpaRepository<Ticket, Long> {
    Optional<Ticket> findByTicketCode(String ticketCode);

    List<Ticket> findByOrderId(Long orderId);

    List<Ticket> findByUserId(Long userId);

    boolean existsByOrderId(Long orderId);
}