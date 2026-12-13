package org.campuslab.bookings.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.campuslab.bookings.client.CatalogStockClient;
import org.campuslab.bookings.dto.BookingRequest;
import org.campuslab.bookings.dto.BookingResponse;
import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.exception.BookingOverlapException;
import org.campuslab.bookings.exception.InvalidStatusTransitionException;
import org.campuslab.bookings.exception.ResourceNotFoundException;
import org.campuslab.bookings.mapper.BookingMapper;
import org.campuslab.bookings.messaging.producer.BookingCommandProducer;
import org.campuslab.bookings.messaging.producer.BookingEventProducer;
import org.campuslab.bookings.repository.BookingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lógica de negocio de reservas:
 * - crear y consultar reservas
 * - cambiar de estado respetando la máquina de estados
 * - mover el stock del equipo en ms-catalog al aprobar / devolver / cancelar
 * - publicar eventos a Kafka y comandos a RabbitMQ según lo que pasó
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BookingService {

    private final BookingRepository repository;
    private final BookingMapper mapper;
    private final BookingEventProducer kafkaProducer;
    private final BookingCommandProducer rabbitProducer;
    private final CatalogStockClient stockClient;

    // Estados en los que una reserva ocupa el recurso (los finales lo liberan)
    private static final List<BookingStatus> ESTADOS_ACTIVOS =
            List.of(BookingStatus.SOLICITADA, BookingStatus.APROBADA,
                    BookingStatus.EN_PREPARACION, BookingStatus.EN_USO);

    // Estados en los que la reserva ya tomó su unidad de stock (desde APROBADA hasta antes de devolverla)
    private static final Set<BookingStatus> ESTADOS_CON_STOCK_TOMADO =
            EnumSet.of(BookingStatus.APROBADA, BookingStatus.EN_PREPARACION, BookingStatus.EN_USO);

    // Transiciones válidas de la máquina de estados (quién puede ir a dónde)
    private static final Map<BookingStatus, Set<BookingStatus>> TRANSICIONES_VALIDAS = Map.of(
            BookingStatus.SOLICITADA, EnumSet.of(BookingStatus.APROBADA, BookingStatus.CANCELADA),
            BookingStatus.APROBADA, EnumSet.of(BookingStatus.EN_PREPARACION, BookingStatus.CANCELADA),
            BookingStatus.EN_PREPARACION, EnumSet.of(BookingStatus.EN_USO, BookingStatus.CANCELADA),
            BookingStatus.EN_USO, EnumSet.of(BookingStatus.DEVUELTA),
            BookingStatus.DEVUELTA, EnumSet.noneOf(BookingStatus.class),  // estado final
            BookingStatus.CANCELADA, EnumSet.noneOf(BookingStatus.class)  // estado final
    );

    /**
     * Crea una reserva nueva. Siempre nace en SOLICITADA.
     * El email del estudiante puede venir en el body o tomarse del JWT.
     * El nombre del JWT solo se guarda si la reserva es para quien la crea.
     */
    @Transactional
    public BookingResponse create(BookingRequest request, String emailDesdeJwt, String nombreDesdeJwt) {
        // Validación de negocio: el fin debe ser posterior al inicio
        if (!request.endTime().isAfter(request.startTime())) {
            throw new IllegalArgumentException("endTime debe ser posterior a startTime");
        }

        // Validación de negocio: no se reservan horarios que ya pasaron
        if (request.startTime().isBefore(LocalDateTime.now())) {
            throw new IllegalArgumentException("startTime no puede estar en el pasado");
        }

        // El recurso debe existir realmente en ms-catalog (antes se aceptaban
        // reservas de recursos inexistentes y quedaban como datos basura)
        if (!stockClient.exists(request.resourceId())) {
            throw new ResourceNotFoundException(
                    "El recurso " + request.resourceId() + " no existe en el catálogo");
        }

        // Un mismo recurso no puede tener dos reservas activas que se solapen
        if (repository.existsOverlappingActive(
                request.resourceId(), request.startTime(), request.endTime(), ESTADOS_ACTIVOS)) {
            throw new BookingOverlapException(
                    "El recurso " + request.resourceId() + " ya tiene una reserva activa "
                            + "que se solapa con ese horario");
        }

        // Prioridad: lo que envía el body, si no, el email del token
        String studentEmail = request.studentEmail() != null ? request.studentEmail() : emailDesdeJwt;

        String studentName = studentEmail != null && studentEmail.equalsIgnoreCase(emailDesdeJwt)
                ? nombreDesdeJwt : null;

        Booking booking = mapper.toEntity(request, studentEmail, studentName);
        Booking guardada = repository.save(booking);

        // El evento "se solicitó una reserva" alimenta report y audit por Kafka
        kafkaProducer.publishBookingEvent(guardada, BookingStatus.SOLICITADA);

        // Correo con los datos y el QR, para no tener que iniciar sesión al retirar
        rabbitProducer.sendEmailCommand(guardada, "Tu reserva fue registrada");

        log.info("Reserva creada id={} para resourceId={}", guardada.getId(), guardada.getResourceId());
        return mapper.toResponse(guardada);
    }

    // Busca una reserva por id o lanza 404
    @Transactional(readOnly = true)
    public BookingResponse getById(Long id) {
        return mapper.toResponse(findOrThrow(id));
    }

    /**
     * Lista con filtros opcionales para GET /api/bookings?status=...&from=...&to=...
     * Los tres filtros son opcionales: si vienen null se ignoran.
     */
    @Transactional(readOnly = true)
    public List<BookingResponse> findByFilters(BookingStatus status, LocalDateTime from, LocalDateTime to) {
        return repository.findByFilters(status, from, to)
                .stream()
                .map(mapper::toResponse)
                .toList();
    }

    /**
     * Cambia el estado de una reserva validando la máquina de estados.
     * Luego publica el evento en Kafka y dispara los comandos de notificación
     * que correspondan según el nuevo estado.
     */
    @Transactional
    public BookingResponse updateStatus(Long id, BookingStatus nuevoEstado) {
        Booking booking = findOrThrow(id);
        BookingStatus actual = booking.getStatus();

        // Regla central del negocio: no se permiten saltos (ej: SOLICITADA -> EN_USO)
        if (!TRANSICIONES_VALIDAS.get(actual).contains(nuevoEstado)) {
            throw new InvalidStatusTransitionException(actual, nuevoEstado);
        }

        booking.setStatus(nuevoEstado);
        booking.setUpdatedAt(LocalDateTime.now());
        Booking actualizada = repository.save(booking);

        // 0) Stock del equipo en ms-catalog. Va ANTES de avisar a nadie: si no hay unidades (409) o el
        //    catálogo no responde (503) la excepción revierte la transacción y no sale ningún evento ni correo.
        moverStockDelEquipo(actualizada, actual, nuevoEstado);

        // 1) Evento a Kafka: fuente de verdad para reportería y auditoría
        kafkaProducer.publishBookingEvent(actualizada, nuevoEstado);

        // 2) Comandos a RabbitMQ según el nuevo estado (notificaciones y vouchers)
        switch (nuevoEstado) {
            case APROBADA -> rabbitProducer.sendEmailCommand(actualizada, "Tu reserva fue APROBADA");
            case EN_PREPARACION -> {
                // El técnico recibe su ticket de preparación de sala/equipo
                rabbitProducer.sendPrepTicketCommand(actualizada);
            }
            case EN_USO -> {
                // Se genera el vale de retiro en PDF
                rabbitProducer.sendVoucherCommand(actualizada, "VALE_RETIRO");
            }
            case DEVUELTA -> {
                rabbitProducer.sendEmailCommand(actualizada, "Devolución registrada. Gracias");
                rabbitProducer.sendVoucherCommand(actualizada, "ACTA_DEVOLUCION");
            }
            case CANCELADA -> {
                rabbitProducer.sendEmailCommand(actualizada, "Tu reserva fue CANCELADA");
            }
            default -> { /* SOLICITADA no aplica aquí: es el estado inicial */ }
        }

        log.info("Reserva {} cambió de {} a {}", id, actual, nuevoEstado);
        return mapper.toResponse(actualizada);
    }

    /**
     * Una reserva aprobada tiene tomada 1 unidad del equipo hasta que se devuelve o se cancela:
     *  - SOLICITADA -> APROBADA: toma la unidad (sin unidades, no se aprueba)
     *  - -> DEVUELTA, o -> CANCELADA habiendo sido aprobada: la devuelve
     *  - SOLICITADA -> CANCELADA nunca tomó nada, no hay qué devolver
     * ms-catalog decide qué recursos descuentan stock (hoy solo los equipos) y es idempotente por reserva.
     */
    private void moverStockDelEquipo(Booking booking, BookingStatus desde, BookingStatus hacia) {
        if (hacia == BookingStatus.APROBADA) {
            stockClient.hold(booking.getResourceId(), booking.getId());
        } else if (hacia == BookingStatus.DEVUELTA
                || (hacia == BookingStatus.CANCELADA && ESTADOS_CON_STOCK_TOMADO.contains(desde))) {
            stockClient.release(booking.getResourceId(), booking.getId());
        }
    }

    // Busca la reserva o lanza la excepción que el handler convierte en 404
    private Booking findOrThrow(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Reserva no encontrada: id=" + id));
    }
}
