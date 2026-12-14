package org.campuslab.bookings.messaging.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;

import org.campuslab.bookings.config.KafkaTopicsProperties;
import org.campuslab.bookings.config.KafkaTopicsProperties.TopicSpec;
import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.messaging.event.BookingEventPayload;
import org.campuslab.bookings.security.Actor;
import org.campuslab.bookings.security.ActorProvider;
import org.campuslab.bookings.messaging.outbox.OutboxWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** El evento que consumen audit y report lleva la reserva Y quién ejecutó la acción, tipado y con trazabilidad. */
@SuppressWarnings("unchecked")
class BookingEventProducerTest {

    private final OutboxWriter outbox = mock(OutboxWriter.class);
    private final ActorProvider actorProvider = mock(ActorProvider.class);
    private BookingEventProducer producer;

    @BeforeEach
    void setUp() {
        // nombre inventado a propósito: prueba que el productor no tiene el tópico escrito a mano
        KafkaTopicsProperties topics = new KafkaTopicsProperties((short) 3, (short) 2,
                new TopicSpec("eventos.de.prueba", 3, "delete", 604_800_000L));
        producer = new BookingEventProducer(outbox, actorProvider, topics);
    }

    @Test
    void elEventoIncluyeAQuienLoEjecutoYDesdeDonde() {
        when(actorProvider.current()).thenReturn(new Actor("tec@duocuc.cl", "Rodrigo Muñoz", "TECNICO", "200.1.2.3"));

        producer.publishBookingEvent(reserva(), BookingStatus.APROBADA);

        EventEnvelope<BookingEventPayload> envelope = enviado().value();
        assertThat(envelope.type()).isEqualTo("BOOKING_APROBADA");
        assertThat(envelope.eventId()).isNotBlank();
        assertThat(envelope.payload()).isEqualTo(new BookingEventPayload(
                7L, 3L, "alumno@duocuc.cl", "APROBADA", "2026-10-20T10:00", "2026-10-20T12:00",
                "tec@duocuc.cl", "Rodrigo Muñoz", "TECNICO", "200.1.2.3"));
    }

    @Test
    void elTopicoSaleDeLaConfiguracionYLaClaveEsElBookingIdParaConservarElOrdenPorReserva() {
        when(actorProvider.current()).thenReturn(Actor.unknown());

        producer.publishBookingEvent(reserva(), BookingStatus.SOLICITADA);

        Publicado record = enviado();
        assertThat(record.topic()).isEqualTo("eventos.de.prueba");
        assertThat(record.key()).isEqualTo("7");
    }

    @Test
    void siNoSePuedeIdentificarAlUsuarioElEventoSaleIgualConActorDesconocido() {
        when(actorProvider.current()).thenThrow(new IllegalStateException("sin contexto"));

        assertThatCode(() -> producer.publishBookingEvent(reserva(), BookingStatus.CANCELADA)).doesNotThrowAnyException();

        BookingEventPayload payload = enviado().value().payload();
        assertThat(payload.actorEmail()).isNull();
        assertThat(payload.status()).isEqualTo("CANCELADA");
    }

    private Publicado enviado() {
        ArgumentCaptor<String> topic = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<EventEnvelope<?>> envelope = ArgumentCaptor.captor();
        verify(outbox).kafka(topic.capture(), key.capture(), envelope.capture());
        return new Publicado(topic.getValue(), key.getValue(), (EventEnvelope<BookingEventPayload>) envelope.getValue());
    }

    private record Publicado(String topic, String key, EventEnvelope<BookingEventPayload> value) {
    }

    private static Booking reserva() {
        return Booking.builder()
                .id(7L).resourceId(3L).studentEmail("alumno@duocuc.cl").status(BookingStatus.SOLICITADA)
                .startTime(LocalDateTime.of(2026, 10, 20, 10, 0)).endTime(LocalDateTime.of(2026, 10, 20, 12, 0))
                .build();
    }
}
