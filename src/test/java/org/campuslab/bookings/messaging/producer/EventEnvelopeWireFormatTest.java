package org.campuslab.bookings.messaging.producer;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.campuslab.bookings.messaging.event.BookingEventPayload;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JsonSerializer;

/**
 * Formato REAL en el que el evento viaja por Kafka (mismo JsonSerializer que usa la aplicación).
 * ms-campuslab-audit y ms-campuslab-report lo consumen: si este formato cambia, hay que ajustar sus consumidores.
 */
class EventEnvelopeWireFormatTest {

    @Test
    void elEventoViajaComoJsonConLosCamposQueConsumenAuditYReport() throws Exception {
        BookingEventPayload payload = new BookingEventPayload(7L, 3L, "alumno@duocuc.cl", "APROBADA",
                "2026-10-20T10:00", "2026-10-20T12:00", "tec@duocuc.cl", "Rodrigo Muñoz", "TECNICO", "200.1.2.3");
        EventEnvelope<BookingEventPayload> envelope = EventEnvelope.of("BOOKING_APROBADA", payload);

        try (JsonSerializer<EventEnvelope<BookingEventPayload>> serializer = new JsonSerializer<>()) {
            String json = new String(serializer.serialize("bookings.events", envelope), StandardCharsets.UTF_8);
            System.out.println("WIRE-FORMAT: " + json);

            JsonNode tree = new ObjectMapper().readTree(json);
            assertThat(tree.get("type").asText()).isEqualTo("BOOKING_APROBADA");
            assertThat(tree.get("eventId").asText()).isNotBlank();
            assertThat(tree.get("traceId").asText()).isNotBlank();
            assertThat(tree.get("correlationId").asText()).isNotBlank();
            assertThat(tree.has("timestamp")).isTrue();
            JsonNode body = tree.get("payload");
            assertThat(body.get("bookingId").asLong()).isEqualTo(7L);
            assertThat(body.get("resourceId").asLong()).isEqualTo(3L);
            assertThat(body.get("studentEmail").asText()).isEqualTo("alumno@duocuc.cl");
            assertThat(body.get("status").asText()).isEqualTo("APROBADA");
            assertThat(body.get("startTime").asText()).isEqualTo("2026-10-20T10:00");
            assertThat(body.get("endTime").asText()).isEqualTo("2026-10-20T12:00");
            assertThat(body.get("actorRole").asText()).isEqualTo("TECNICO");
            assertThat(body.get("clientIp").asText()).isEqualTo("200.1.2.3");
        }
    }

    @Test
    void losCamposDelActorSinUsuarioViajanComoNullYNoDesaparecen() throws Exception {
        BookingEventPayload payload = new BookingEventPayload(7L, 3L, "alumno@duocuc.cl", "SOLICITADA",
                "2026-10-20T10:00", "2026-10-20T12:00", null, null, null, null);

        try (JsonSerializer<EventEnvelope<BookingEventPayload>> serializer = new JsonSerializer<>()) {
            JsonNode body = new ObjectMapper().readTree(serializer.serialize("t", EventEnvelope.of("BOOKING_SOLICITADA", payload)))
                    .get("payload");

            assertThat(body.has("actorEmail")).isTrue();
            assertThat(body.get("actorEmail").isNull()).isTrue();
        }
    }
}
