package org.campuslab.bookings.messaging.producer;

import java.time.Instant;
import java.util.UUID;

/**
 * Envelope (sobre) común que envuelve TODOS los mensajes que salen de este servicio,
 * tanto a Kafka como a RabbitMQ. Es requisito del proyecto:
 * type, eventId, timestamp, traceId, correlationId + payload.
 *
 * El payload es genérico: los eventos de Kafka llevan un DTO tipado (BookingEventPayload) y los comandos
 * de RabbitMQ un mapa de datos del comando. En el cable el formato es el mismo JSON.
 */
public record EventEnvelope<T>(
        String type,          // qué tipo de mensaje es (ej: "BOOKING_APROBADA", "email.send")
        String eventId,       // id único del mensaje, sirve para idempotencia en los consumidores
        Instant timestamp,    // momento de creación del mensaje
        String traceId,       // id de trazabilidad de la operación completa
        String correlationId, // id que correlaciona request <-> respuesta
        T payload             // los datos del evento en sí
) {
    // Factory para crear el envelope sin repetir boilerplate en cada envío
    public static <T> EventEnvelope<T> of(String type, T payload) {
        String id = UUID.randomUUID().toString();
        return new EventEnvelope<>(type, id, Instant.now(), id, id, payload);
    }
}
