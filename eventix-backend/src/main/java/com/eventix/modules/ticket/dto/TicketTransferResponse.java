package com.eventix.modules.ticket.dto;

import com.eventix.modules.ticket.entity.TransferStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketTransferResponse {
    private Long id;
    private Long ticketId;
    private String ticketCode;
    private String seatNumber;
    private Long zoneId;
    private String zoneName;
    private String zoneType;
    private Long eventId;
    private String eventTitle;
    private String eventVenue;
    private Instant eventStartDate;

    private Long fromUserId;
    private String fromUserName;
    private String fromUserMaskedEmail;

    private Long toUserId;
    private String toUserName;
    private String toUserMaskedEmail;

    private TransferStatus status;
    private String note;
    private Instant expiresAt;
    private Instant respondedAt;
    private Instant createdAt;
}

