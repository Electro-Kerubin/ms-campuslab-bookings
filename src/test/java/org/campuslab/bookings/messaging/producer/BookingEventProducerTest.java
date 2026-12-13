package org.campuslab.bookings.messaging.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.campuslab.bookings.config.KafkaTopicsProperties;
import org.campuslab.bookings.config.KafkaTopicsProperties.TopicSpec;
import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.messaging.event.BookingEventPayload;
import org.campuslab.bookings.security.Actor;
import org.campuslab.bookings.security.ActorProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/** El evento que consumen audit y report lleva la reserva Y quién ejecutó la acción, tipado y con trazabilidad. */
@SuppressWarnings("unchecked")
class BookingEventProducerTest {

    private final KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
    private final ActorProvider actorProvider = mock(ActorProvider.class);
    private BookingEventProducer producer;

    @BeforeEach
    void setUp() {
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.<SendResult<String, Object>>completedFuture(null));
        // nombre inventado a propósito: prueba que el productor no tiene el tópico escrito a mano
        KafkaTopicsProperties topics = new KafkaTopicsProperties((short) 3, (short) 2,
                new TopicSpec("eventos.de.prueba", 3, "delete", 604_800_000L));
        producer = new BookingEventProducer(kafkaTemplate, actorProvider, topics);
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

        ProducerRecord<String, EventEnvelope<BookingEventPayload>> record = enviado();
        assertThat(record.topic()).isEqualTo("eventos.de.prueba");
        assertThat(record.key()).isEqualTo("7");
    }

    @Test
    void laTrazabilidadViajaTambienEnLosHeadersDeKafka() {
        when(actorProvider.current()).thenReturn(Actor.unknown());

        producer.publishBookingEvent(reserva(), BookingStatus.EN_USO);

        ProducerRecord<String, EventEnvelope<BookingEventPayload>> record = enviado();
        EventEnvelope<BookingEventPayload> envelope = record.value();
        assertThat(header(record, "eventType")).isEqualTo("BOOKING_EN_USO");
        assertThat(header(record, "eventId")).isEqualTo(envelope.eventId());
        assertThat(header(record, "traceId")).isEqualTo(envelope.traceId());
        assertThat(header(record, "correlationId")).isEqualTo(envelope.correlationId());
    }

    @Test
    void siNoSePuedeIdentificarAlUsuarioElEventoSaleIgualConActorDesconocido() {
        when(actorProvider.current()).thenThrow(new IllegalStateException("sin contexto"));

        assertThatCode(() -> producer.publishBookingEvent(reserva(), BookingStatus.CANCELADA)).doesNotThrowAnyException();

        BookingEventPayload payload = enviado().value().payload();
        assertThat(payload.actorEmail()).isNull();
        assertThat(payload.status()).isEqualTo("CANCELADA");
    }

    @Test
    void siKafkaFallaLaOperacionDeNegocioNoSeCae() {
        when(actorProvider.current()).thenReturn(Actor.unknown());
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenThrow(new IllegalStateException("broker caído"));

        assertThatCode(() -> producer.publishBookingEvent(reserva(), BookingStatus.APROBADA)).doesNotThrowAnyException();
    }

    @Test
    void siElEnvioAsincronoFallaSoloSeRegistraYNoSeLanzaNada() {
        when(actorProvider.current()).thenReturn(Actor.unknown());
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.<SendResult<String, Object>>failedFuture(new IllegalStateException("sin líder")));

        assertThatCode(() -> producer.publishBookingEvent(reserva(), BookingStatus.APROBADA)).doesNotThrowAnyException();
    }

    private ProducerRecord<String, EventEnvelope<BookingEventPayload>> enviado() {
        ArgumentCaptor<ProducerRecord<String, Object>> record = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(record.capture());
        ProducerRecord<String, Object> sent = record.getValue();
        return new ProducerRecord<>(sent.topic(), sent.partition(), sent.key(),
                (EventEnvelope<BookingEventPayload>) sent.value(), sent.headers());
    }

    private static String header(ProducerRecord<?, ?> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    private static Booking reserva() {
        return Booking.builder()
                .id(7L).resourceId(3L).studentEmail("alumno@duocuc.cl").status(BookingStatus.SOLICITADA)
                .startTime(LocalDateTime.of(2026, 10, 20, 10, 0)).endTime(LocalDateTime.of(2026, 10, 20, 12, 0))
                .build();
    }
}
