package org.campuslab.bookings.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Tópicos Kafka que este servicio usa y cómo se administran (prefijo campuslab.kafka.topics en application.yml).
 * Es la única fuente de estos nombres y parámetros: el productor y la declaración de tópicos los leen de aquí.
 *
 * Topología del proyecto (CONTEXT.md §9). Este servicio es el dueño de bookings.events:
 * <pre>
 *  tópico           particiones  réplicas  cleanup  retención  por qué
 *  bookings.events  3            3         delete   7 días     fuente de verdad de la reserva; alimenta reportería y auditoría
 * </pre>
 */
@Validated
@ConfigurationProperties(prefix = "campuslab.kafka.topics")
public record KafkaTopicsProperties(
        /** Copias de cada partición. 3 en el clúster del proyecto; 1 en el Kafka de desarrollo de un solo broker. */
        @Min(1) @DefaultValue("3") short replicas,
        /** Réplicas que deben confirmar una escritura con acks=all. Nunca supera a "replicas". */
        @Min(1) @DefaultValue("2") short minInsyncReplicas,
        @Valid @NotNull TopicSpec bookingsEvents
) {

    /** Un tópico: nombre, paralelismo máximo (particiones) y cuánto tiempo se conserva. */
    public record TopicSpec(
            @NotBlank String name,
            @Min(1) int partitions,
            @NotBlank @Pattern(regexp = "delete|compact|compact,delete", message = "cleanupPolicy: delete, compact o compact,delete")
            String cleanupPolicy,
            @NotNull @Min(-1) Long retentionMs
    ) {
    }

    /** min.insync.replicas efectivo: con 1 réplica no puede exigirse 2 (ningún productor con acks=all podría escribir). */
    public short effectiveMinInsyncReplicas() {
        return (short) Math.min(minInsyncReplicas, replicas);
    }
}
