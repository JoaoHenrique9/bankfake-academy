package com.bankfake.transfer.config;

import com.bankfake.transfer.event.TransferEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;

/** Só existe no perfil full: no lite nem o tópico é declarado, então nada tenta falar com o broker. */
@Configuration
@ConditionalOnProperty(name = "bankfake.profile", havingValue = "full", matchIfMissing = true)
public class KafkaConfig {

    @Bean
    public NewTopic transferEventsTopic() {
        return TopicBuilder.name(TransferEventPublisher.TOPIC).partitions(3).replicas(1).build();
    }

    /** Usa o ObjectMapper do Boot (Instant como ISO-8601) e não envia cabeçalhos de tipo. */
    @Bean
    @SuppressWarnings({"rawtypes", "unchecked"})
    public DefaultKafkaProducerFactoryCustomizer jsonSerializerCustomizer(ObjectMapper mapper) {
        return factory -> {
            DefaultKafkaProducerFactory raw = (DefaultKafkaProducerFactory) factory;
            raw.setKeySerializer(new StringSerializer());
            raw.setValueSerializer(new JsonSerializer<>(mapper).noTypeInfo());
        };
    }
}
