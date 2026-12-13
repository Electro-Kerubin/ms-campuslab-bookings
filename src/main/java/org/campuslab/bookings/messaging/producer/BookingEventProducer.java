package org.campuslab.bookings.messaging.producer;

import java.nio.charset.StandardCharsets;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.campuslab.bookings.config.KafkaTopicsProperties;
import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.messaging.event.BookingEventPayload;
import org.campuslab.bookings.security.Actor;
import org.campuslab.bookings.security.ActorProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publica eventos de reserva al tópico Kafka "bookings.events" (nombre en campuslab.kafka.topics).
 * Esos eventos son la fuente de verdad para ms-report y ms-audit,
 * por eso se envían DESPUÉS de guardar el cambio en la base de datos.
 *
 * Garantías del productor (ver spring.kafka.producer en application.yml): acks=all + idempotencia = un evento se
 * confirma solo cuando las réplicas sincronizadas lo tienen y un reintento nunca lo duplica.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BookingEventProducer {

    // Headers de Kafka con la trazabilidad del evento: los consumidores los ponen en el log (MDC) sin abrir el JSON
    public static final String HEADER_EVENT_TYPE = "eventType";
    public static final String HEADER_EVENT_ID = "eventId";
    public static final String HEADER_TRACE_ID = "traceId";
    public static final String HEADER_CORRELATION_ID = "correlationId";

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ActorProvider actorProvider;
    private final KafkaTopicsProperties topics;

    // Publica un evento del tipo "BOOKING_<NUEVO_ESTADO>" con los datos de la reserva
    //
    // Best-effort: si Kafka no está disponible (dev local sin el broker
    // levantado, o una caída puntual), NO debe tumbar la operación de
    // negocio que lo dispara (crear/cambiar estado de una reserva). Kafka
    // es la fuente de verdad para report/audit, no para bookings mismo.
    public void publishBookingEvent(Booking booking, BookingStatus nuevoEstado) {
        // Quién ejecutó la acción y desde dónde: lo necesita ms-campuslab-audit (trazabilidad)
        BookingEventPayload payload = BookingEventPayload.of(booking, nuevoEstado, currentActor());
        EventEnvelope<BookingEventPayload> envelope = EventEnvelope.of("BOOKING_" + nuevoEstado.name(), payload);
        String topic = topics.bookingsEvents().name();

        try {
            // Usamos el bookingId como clave para que todos los eventos
            // de una misma reserva caigan en la misma partición (orden garantizado).
            ProducerRecord<String, Object> record =
                    new ProducerRecord<>(topic, null, String.valueOf(booking.getId()), envelope);
            addHeader(record, HEADER_EVENT_TYPE, envelope.type());
            addHeader(record, HEADER_EVENT_ID, envelope.eventId());
            addHeader(record, HEADER_TRACE_ID, envelope.traceId());
            addHeader(record, HEADER_CORRELATION_ID, envelope.correlationId());

            kafkaTemplate.send(record)
                    .exceptionally(ex -> {
                        log.warn("No se pudo publicar evento Kafka (bookingId={}, type={}, traceId={}): {}",
                                booking.getId(), envelope.type(), envelope.traceId(), ex.getMessage());
                        return null;
                    });
            log.info("Evento Kafka encolado en {}: type={}, bookingId={}, traceId={}",
                    topic, envelope.type(), booking.getId(), envelope.traceId());
        } catch (Exception ex) {
            // send() puede lanzar de forma síncrona (ej: no logra obtener
            // metadata del cluster dentro de max.block.ms).
            log.warn("No se pudo encolar evento Kafka (bookingId={}, type={}): {}",
                    booking.getId(), envelope.type(), ex.getMessage());
        }
    }

    private static void addHeader(ProducerRecord<String, Object> record, String name, String value) {
        if (value != null) {
            record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    // Igual que el envío a Kafka, identificar al usuario no puede tumbar la operación de negocio
    private Actor currentActor() {
        try {
            return actorProvider.current();
        } catch (Exception ex) {
            log.warn("No se pudo identificar al usuario del evento: {}", ex.getMessage());
            return Actor.unknown();
        }
    }
}
