package org.campuslab.bookings.messaging.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface OutboxRepository extends JpaRepository<OutboxMessage, Long> {

    List<OutboxMessage> findTop50BySentAtIsNullOrderByIdAsc();

    @Transactional
    long deleteBySentAtBefore(Instant limit);
}
