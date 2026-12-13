package org.campuslab.bookings.dto;

import java.time.LocalDateTime;

/**
 * Respuesta estándar al consultar o crear una reserva.
 * Nunca exponemos la entidad JPA directamente.
 */
public record BookingResponse(
        Long id,
        Long resourceId,
        String studentEmail,
        String studentName,
        String purpose,
        LocalDateTime startTime,
        LocalDateTime endTime,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    /** La misma respuesta sin el nombre de quien reservó. */
    public BookingResponse sinNombre() {
        return new BookingResponse(id, resourceId, studentEmail, null, purpose, startTime, endTime, status,
                createdAt, updatedAt);
    }
}
