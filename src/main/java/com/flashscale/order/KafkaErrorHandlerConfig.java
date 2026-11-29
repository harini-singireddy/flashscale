package com.flashscale.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
public class KafkaErrorHandlerConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorHandlerConfig.class);

    /** DLT suffix appended by DeadLetterPublishingRecoverer (orders.created -> orders.created.DLT). */
    private static final String DLT_SUFFIX = ".DLT";

    /**
     * Retries transient failures with exponential backoff (1s, 2s, 4s = ~7s total),
     * then publishes the failed record to orders.created.DLT and commits the offset.
     *
     * Without this handler:
     *  - Any exception would propagate from the listener
     *  - Spring Kafka would NOT commit the offset
     *  - The same message would be redelivered infinitely
     *  - One poison message would block the entire partition
     */
    @Bean
    public DefaultErrorHandler errorHandler(KafkaTemplate<String, Object> kafkaTemplate) {
        ExponentialBackOff backOff = new ExponentialBackOff(1000L, 2.0);
        backOff.setMaxElapsedTime(10_000L); // cap total retry time at 10s

        DeadLetterPublishingRecoverer recoverer =
                new DeadLetterPublishingRecoverer(kafkaTemplate,
                        (record, ex) -> new org.apache.kafka.common.TopicPartition(
                                record.topic() + DLT_SUFFIX,
                                record.partition()));

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.setRetryListeners((record, ex, deliveryAttempt) ->
                log.warn("Retry attempt {} for topic={} partition={} offset={} key={}: {}",
                        deliveryAttempt,
                        record.topic(),
                        record.partition(),
                        record.offset(),
                        record.key(),
                        ex.getMessage()));

        return handler;
    }
}
