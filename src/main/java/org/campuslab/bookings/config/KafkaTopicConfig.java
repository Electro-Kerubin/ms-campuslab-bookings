package org.campuslab.bookings.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.campuslab.bookings.config.KafkaTopicsProperties.TopicSpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declara el tópico del que este servicio es dueño, con sus particiones, réplicas y configuración. Spring Boot
 * (KafkaAdmin) lo crea al arrancar si no existe; si ya existe no lo toca (no pisa lo que haya ajustado el
 * administrador de Kafka) y, si hay menos particiones que las declaradas, agrega las que faltan.
 *
 * Los parámetros de administración, y por qué:
 *  - partitions  = paralelismo máximo de los consumer groups (audit y report pueden escalar hasta 3 instancias cada uno)
 *  - replicas    = tolerancia a fallos: con 3, el clúster sigue sirviendo aunque caiga un broker
 *  - min.insync.replicas = con acks=all una escritura se confirma con al menos 2 réplicas al día: no se pierde un evento
 *                  aunque un broker caiga justo después
 *  - cleanup.policy / retention.ms = cuánto se conserva (bookings.events: 7 días; permite reprocesar o sumar un consumidor nuevo)
 *
 * El clúster de campuslab-infra desactiva la creación automática de tópicos: sin esta declaración (o sin el administrador
 * de Kafka / los scripts de infra) el tópico no existiría.
 */
@Configuration
@EnableConfigurationProperties(KafkaTopicsProperties.class)
public class KafkaTopicConfig {

    @Bean
    public NewTopic bookingsEventsTopic(KafkaTopicsProperties topics) {
        return build(topics.bookingsEvents(), topics);
    }

    private static NewTopic build(TopicSpec spec, KafkaTopicsProperties topics) {
        return TopicBuilder.name(spec.name())
                .partitions(spec.partitions())
                .replicas(topics.replicas())
                .config("cleanup.policy", spec.cleanupPolicy())
                .config("retention.ms", String.valueOf(spec.retentionMs()))
                .config("min.insync.replicas", String.valueOf(topics.effectiveMinInsyncReplicas()))
                .build();
    }
}
