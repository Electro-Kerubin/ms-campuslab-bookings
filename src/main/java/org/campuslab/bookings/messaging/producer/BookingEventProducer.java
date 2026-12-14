package org.campuslab.bookings.messaging.producer;


import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.campuslab.bookings.config.KafkaTopicsProperties;
import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.messaging.event.BookingEventPayload;
import org.campuslab.bookings.security.Actor;
import org.campuslab.bookings.security.ActorProvider;
import org.campuslab.bookings.messaging.outbox.OutboxWriter;
import org.springframework.stereotype.Component;

/**
 * Publica eventos de reserva al tópico Kafka "bookings.events" (nombre en campuslab.kafka.topics).
 * Esos eventos son la fuente de verdad para ms-report y ms-audit. No se envían directo: se anotan en el outbox dentro
 * de la transacción de la reserva y OutboxRelay los publica (con sus headers de trazabilidad) cuando ya está guardada.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BookingEventProducer {

    private final OutboxWriter outbox;
    private final ActorProvider actorProvider;
    private final KafkaTopicsProperties topics;

    // Anota un evento "BOOKING_<NUEVO_ESTADO>" con los datos de la reserva. El bookingId es la clave, así todos los
    // eventos de una misma reserva caen en la misma partición (orden garantizado).
    public void publishBookingEvent(Booking booking, BookingStatus nuevoEstado) {
        // Quién ejecutó la acción y desde dónde: lo necesita ms-campuslab-audit (trazabilidad)
        BookingEventPayload payload = BookingEventPayload.of(booking, nuevoEstado, currentActor());
        EventEnvelope<BookingEventPayload> envelope = EventEnvelope.of("BOOKING_" + nuevoEstado.name(), payload);

        outbox.kafka(topics.bookingsEvents().name(), String.valueOf(booking.getId()), envelope);
        log.info("Evento anotado en el outbox: type={}, bookingId={}, traceId={}",
                envelope.type(), booking.getId(), envelope.traceId());
    }

    // Identificar al usuario no puede tumbar la operación de negocio
    private Actor currentActor() {
        try {
            return actorProvider.current();
        } catch (Exception ex) {
            log.warn("No se pudo identificar al usuario del evento: {}", ex.getMessage());
            return Actor.unknown();
        }
    }
}
