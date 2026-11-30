package com.ledgerpay.notification.messaging;

import org.apache.activemq.RedeliveryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.activemq.autoconfigure.ActiveMQConnectionFactoryCustomizer;
import org.springframework.boot.jms.autoconfigure.DefaultJmsListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.annotation.EnableJms;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;

import com.ledgerpay.notification.config.NotificationProperties;
import com.ledgerpay.notification.domain.PoisonMessageException;

import jakarta.jms.ConnectionFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * How messages are received.
 *
 * <h2>Transacted session = acknowledgement tied to success</h2>
 * With {@code sessionTransacted = true} a message is removed from the queue only when the
 * listener method returns normally (the session commits). If the method throws, the session
 * rolls back and the broker still has the message - it is delivered again. Compare the default
 * AUTO_ACKNOWLEDGE mode, where a message can be acknowledged and then lost if processing crashes.
 *
 * <h2>Redelivery and the dead-letter queue</h2>
 * A message that keeps failing must not be retried forever ("poison message"), or it blocks
 * everything behind it. The redelivery policy says: try again after 1 s, 2 s, 4 s; then give up.
 * The broker then moves the message to {@code DLQ.<queue>} (configured in
 * infra/activemq/activemq.xml), where it waits for a person.
 */
@Configuration
@EnableJms
public class JmsConfig {

    public static final String LISTENER_FACTORY = "eventListenerFactory";

    private static final Logger log = LoggerFactory.getLogger(JmsConfig.class);

    @Bean
    LedgerPayEventMessageConverter eventMessageConverter(JsonMapper jsonMapper) {
        return new LedgerPayEventMessageConverter(jsonMapper);
    }

    /**
     * Spring Boot builds the ActiveMQ connection factory; a customizer bean lets us adjust it.
     * In ActiveMQ the redelivery policy lives on the CLIENT: the consumer itself waits and
     * re-delivers, and tells the broker to dead-letter the message after the last attempt.
     */
    @Bean
    ActiveMQConnectionFactoryCustomizer redeliveryPolicyCustomizer(NotificationProperties properties) {
        return factory -> {
            RedeliveryPolicy policy = factory.getRedeliveryPolicy();
            policy.setMaximumRedeliveries(properties.maxRedeliveries());
            policy.setInitialRedeliveryDelay(properties.initialRedeliveryDelay().toMillis());
            policy.setUseExponentialBackOff(true);
            policy.setBackOffMultiplier(2.0);
        };
    }

    /**
     * The factory behind every {@code @JmsListener} of this service.
     * The Boot configurer applies the usual defaults first; then we set what matters here.
     */
    @Bean(LISTENER_FACTORY)
    DefaultJmsListenerContainerFactory eventListenerFactory(ConnectionFactory connectionFactory,
                                                            DefaultJmsListenerContainerFactoryConfigurer configurer,
                                                            LedgerPayEventMessageConverter converter,
                                                            NotificationProperties properties) {
        DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setSessionTransacted(true);
        // "2-5": at least 2 consumers per queue, up to 5 under load
        factory.setConcurrency(properties.listenerConcurrency());
        factory.setMessageConverter(converter);
        // Called for every exception that leaves a listener. The exception still causes the
        // rollback; this only decides how it is logged.
        factory.setErrorHandler(failure -> {
            Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            if (cause instanceof PoisonMessageException) {
                log.error("Poison message, it will end in the dead-letter queue: {}", cause.getMessage());
            } else {
                log.warn("Message handling failed, it will be redelivered: {}", cause.getMessage());
            }
        });
        return factory;
    }
}
