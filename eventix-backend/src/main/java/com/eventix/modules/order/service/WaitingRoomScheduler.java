package com.eventix.modules.order.service;

import com.eventix.modules.event.entity.Event;
import com.eventix.modules.event.entity.EventStatus;
import com.eventix.modules.event.repository.EventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Worker tự động xả van phòng chờ định kỳ mỗi 5 giây cho các sự kiện đang PUBLISHED.
 * Mỗi lượt bốc tối đa 10 user đứng đầu Redis ZSET để cấp sẵn Pass Token.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WaitingRoomScheduler {

    private final EventRepository eventRepository;
    private final WaitingRoomService waitingRoomService;

    private static final int RELEASE_BATCH_SIZE = 10;

    @Scheduled(fixedDelay = 5000)
    public void releaseWaitingRoomBatches() {
        List<Event> publishedEvents = eventRepository.findByStatus(EventStatus.PUBLISHED);
        for (Event event : publishedEvents) {
            try {
                waitingRoomService.releaseNextUsers(event.getId(), RELEASE_BATCH_SIZE);
            } catch (Exception ex) {
                log.error("❌ Lỗi xả van phòng chờ cho sự kiện [{}]", event.getId(), ex);
            }
        }
    }
}

