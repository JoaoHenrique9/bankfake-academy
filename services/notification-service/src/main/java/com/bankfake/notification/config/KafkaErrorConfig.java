package com.bankfake.notification.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.serializer.JsonSerializer;

/**
 * Tratamento de erro do consumidor: 3 retries (4 entregas no total) com backoff exponencial 200 ms x2.0
 * (200, 400, 800 ms) e, esgotados, publicação em {@code transfer-events.DLQ} na MESMA partição do registro original.
 * Mensagens não desserializáveis (DeserializationException) são não-retentáveis e vão direto para a DLQ.
 */
@Configuration
public class KafkaErrorConfig {

    public static final String DLQ_TOPIC = "transfer-events.DLQ";

    @Bean
    public NewTopic transferEventsDlq() {
        return TopicBuilder.name(DLQ_TOPIC).partitions(3).replicas(1).build();
    }

    @Bean
    public CommonErrorHandler kafkaErrorHandler(KafkaProperties kafkaProperties, MeterRegistry registry) {
        Counter retries = Counter.builder("bankfake.kafka.retries")
                .description("Tentativas de reentrega (além da primeira) de mensagens Kafka").register(registry);
        Counter dlq = Counter.builder("bankfake.dlq")
                .description("Mensagens enviadas para a DLQ").register(registry);

        Map<String, Object> base = new LinkedHashMap<>();
        base.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaProperties.getBootstrapServers());
        base.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);

        // registro desserializado (objeto) -> JSON; registro não desserializável (bytes originais) -> bytes crus
        Map<String, Object> jsonProps = new LinkedHashMap<>(base);
        jsonProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);
        jsonProps.put(JsonSerializer.ADD_TYPE_INFO_HEADERS, false);
        Map<String, Object> bytesProps = new LinkedHashMap<>(base);
        bytesProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);

        KafkaTemplate<Object, Object> jsonTemplate = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(jsonProps));
        KafkaTemplate<Object, Object> bytesTemplate = new KafkaTemplate<>(
                new DefaultKafkaProducerFactory<>(bytesProps));
        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, bytesTemplate);
        templates.put(Object.class, jsonTemplate);

        DeadLetterPublishingRecoverer publisher = new DeadLetterPublishingRecoverer(templates,
                (ConsumerRecord<?, ?> record, Exception ex) -> new TopicPartition(DLQ_TOPIC, record.partition()));

        DefaultErrorHandler handler = new DefaultErrorHandler((record, ex) -> {
            dlq.increment();
            publisher.accept(record, ex);
        }, backOff());
        handler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                // deliveryAttempt 1 é a entrega original; a partir da 2 são retries
                if (deliveryAttempt > 1) {
                    retries.increment();
                }
            }
        });
        return handler;
    }

    private static ExponentialBackOffWithMaxRetries backOff() {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(200L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(2000L);
        return backOff;
    }
}
