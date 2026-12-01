-- ============================================================================
-- EVENTIX - V3: TICKET TRANSFER & IN-APP NOTIFICATIONS
-- ============================================================================

-- Đảm bảo bảng tickets có updated_at để theo dõi thay đổi trạng thái & chủ sở hữu
ALTER TABLE tickets
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP;

-- Bổ sung index cho tra cứu nhanh vé theo user_id và số điện thoại người dùng
CREATE INDEX IF NOT EXISTS idx_tickets_user_id ON tickets(user_id);
CREATE INDEX IF NOT EXISTS idx_users_phone_number ON users(phone_number);

-- 1. BẢNG YÊU CẦU CHUYỂN NHƯỢNG VÉ (TICKET_TRANSFERS)
-- Chỉ cho phép chuyển cho tài khoản đã đăng ký (to_user_id NOT NULL -> users.id)
CREATE TABLE ticket_transfers (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id BIGINT NOT NULL REFERENCES tickets(id) ON DELETE CASCADE,
    from_user_id BIGINT NOT NULL REFERENCES users(id),
    to_user_id BIGINT NOT NULL REFERENCES users(id),
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING', -- PENDING, ACCEPTED, REJECTED, CANCELLED, EXPIRED
    old_ticket_code VARCHAR(100) NOT NULL,
    new_ticket_code VARCHAR(100),
    note VARCHAR(255),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    responded_at TIMESTAMP WITH TIME ZONE,
    version INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_ticket_transfer_different_users CHECK (from_user_id <> to_user_id)
);

CREATE INDEX idx_ticket_transfers_to_user_status ON ticket_transfers(to_user_id, status);
CREATE INDEX idx_ticket_transfers_from_user_status ON ticket_transfers(from_user_id, status);
CREATE INDEX idx_ticket_transfers_ticket_id ON ticket_transfers(ticket_id);
CREATE INDEX idx_ticket_transfers_expires_at ON ticket_transfers(expires_at) WHERE status = 'PENDING';

-- Chốt chặn mức DB: Mỗi vé tại 1 thời điểm chỉ có tối đa 1 yêu cầu chuyển nhượng PENDING
CREATE UNIQUE INDEX uq_ticket_transfers_pending_ticket
    ON ticket_transfers(ticket_id)
    WHERE status = 'PENDING';

-- 2. BẢNG THÔNG BÁO TRONG ỨNG DỤNG (NOTIFICATIONS)
CREATE TABLE notifications (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type VARCHAR(50) NOT NULL,               -- TICKET_TRANSFER_RECEIVED, TICKET_TRANSFER_ACCEPTED, TICKET_TRANSFER_REJECTED, TICKET_TRANSFER_CANCELLED, TICKET_TRANSFER_EXPIRED
    title VARCHAR(200) NOT NULL,
    message TEXT NOT NULL,
    reference_id BIGINT,                     -- ID của ticket_transfers hoặc resource liên quan
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_notifications_user_created ON notifications(user_id, created_at DESC);
CREATE INDEX idx_notifications_user_unread ON notifications(user_id) WHERE is_read = FALSE;

