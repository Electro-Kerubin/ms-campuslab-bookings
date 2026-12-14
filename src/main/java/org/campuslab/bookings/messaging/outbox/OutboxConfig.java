package org.campuslab.bookings.messaging.outbox;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Activa la tarea que publica el outbox. */
@Configuration
@EnableScheduling
public class OutboxConfig {
}
