package com.shopops.common.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.amqp.RabbitConnectionDetails;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Supplies URL-decoded RabbitMQ connection details from RABBITMQ_URL (compose only injects this). */
@Configuration
@ConditionalOnClass(RabbitProperties.class)
public class RabbitMqConfig {

    @Bean
    @ConditionalOnMissingBean(RabbitConnectionDetails.class)
    public RabbitConnectionDetails shopOpsRabbitConnectionDetails(
            @Value("${spring.rabbitmq.addresses:${RABBITMQ_URL:amqp://guest:guest@localhost:5672/%2f}}")
            String addresses,
            ObjectProvider<RabbitProperties> propertiesProvider) {
        return RabbitMqUrlParser.parse(addresses, propertiesProvider.getIfAvailable());
    }
}
