package com.eventix.modules.event.repository;

import com.eventix.modules.event.entity.Zone;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ZoneRepository extends JpaRepository<Zone, Long> {
    List<Zone> findByEventId(Long eventId);

    @Modifying
    @Query("UPDATE Zone z SET z.availableCapacity = z.availableCapacity - :quantity WHERE z.id = :zoneId AND z.availableCapacity >= :quantity")
    int decrementAvailableCapacity(@Param("zoneId") Long zoneId, @Param("quantity") Integer quantity);
}
