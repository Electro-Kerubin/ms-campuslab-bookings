package org.campuslab.bookings.messaging.event;

import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.security.Actor;

/**
 * Datos de un evento de reserva que viaja por Kafka (tópico bookings.events), dentro del EventEnvelope.
 *
 * Es el contrato con los consumidores (ms-campuslab-audit y ms-campuslab-report): cada uno tiene su propia copia
 * de este DTO y lee solo los campos que necesita (ignoran el resto). Las fechas viajan como texto ISO-8601 para que
 * el formato no dependa de la configuración de Jackson de cada servicio.
 *
 * Los campos del actor (actorEmail, actorName, actorRole, clientIp) pueden ser null: operaciones sin usuario identificable.
 */
public record BookingEventPayload(
        Long bookingId,
        Long resourceId,
        String studentEmail,
        /** Estado NUEVO de la reserva: SOLICITADA, APROBADA, EN_PREPARACION, EN_USO, DEVUELTA o CANCELADA. */
        String status,
        String startTime,
        String endTime,
        String actorEmail,
        String actorName,
        String actorRole,
        String clientIp
) {

    /** Arma el evento con los datos de la reserva y de quien ejecutó la acción. */
    public static BookingEventPayload of(Booking booking, BookingStatus newStatus, Actor actor) {
        return new BookingEventPayload(
                booking.getId(),
                booking.getResourceId(),
                booking.getStudentEmail(),
                newStatus.name(),
                booking.getStartTime().toString(),
                booking.getEndTime().toString(),
                actor.email(),
                actor.name(),
                actor.role(),
                actor.ip());
    }
}
