package com.eventix.modules.ticket.dto;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransferTicketRequest {
    private Long recipientUserId;
    private String identifier;

    @Size(max = 255, message = "Ghi chú không được vượt quá 255 ký tự")
    private String note;
}

