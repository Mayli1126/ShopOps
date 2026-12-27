package com.shopops.common.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.common.config.RabbitMqConfig;
import com.shopops.common.config.RabbitMqUrlParser;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitConnectionDetails;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Guards container wiring: compose injects only RABBITMQ_URL, not host/user/pass properties. */
class RabbitMqUrlConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class))
            .withUserConfiguration(RabbitMqConfig.class);

    @Test
    void applicationYmlUsesRabbitMqUrlAndOutboxTopologyDefaults() throws Exception {
        Path path = Paths.get("src/main/resources/application.yml");
        if (!Files.exists(path)) {
            path = Paths.get("backend-java/src/main/resources/application.yml");
        }
        assertTrue(Files.exists(path), "application.yml must exist");
        @SuppressWarnings("unchecked")
        Map<String, Object> root = new Yaml().load(Files.readString(path));
        @SuppressWarnings("unchecked")
        Map<String, Object> spring = (Map<String, Object>) root.get("spring");
        @SuppressWarnings("unchecked")
        Map<String, Object> rabbit = (Map<String, Object>) spring.get("rabbitmq");
        assertEquals("${RABBITMQ_URL:amqp://guest:guest@localhost:5672/%2f}",
                rabbit.get("addresses"));
        assertFalse(rabbit.containsKey("host"), "must not default to localhost host");
        assertFalse(rabbit.containsKey("port"));
        assertFalse(rabbit.containsKey("virtual-host"));
        assertFalse(rabbit.containsKey("username"));
        assertFalse(rabbit.containsKey("password"));

        @SuppressWarnings("unchecked")
        Map<String, Object> shopops = (Map<String, Object>) root.get("shopops");
        @SuppressWarnings("unchecked")
        Map<String, Object> outbox = (Map<String, Object>) shopops.get("outbox");
        assertEquals("${OUTBOX_EXCHANGE:shopops.events}", outbox.get("exchange"));
        assertEquals("${OUTBOX_AGENT_QUEUE:shopops.agent.events}", outbox.get("agent-queue"));
        assertEquals("${OUTBOX_AGENT_ROUTING_KEY:#}", outbox.get("agent-routing-key"));
    }

    @Test
    void defaultRabbitMqUrlBindsToLocalhostGuestAndRootVhost() {
        runner.withPropertyValues(
                        "spring.rabbitmq.addresses=${RABBITMQ_URL:amqp://guest:guest@localhost:5672/%2f}")
                .run(context -> {
                    CachingConnectionFactory cf = context.getBean(CachingConnectionFactory.class);
                    assertEquals("localhost", cf.getHost());
                    assertEquals(5672, cf.getPort());
                    assertEquals("guest", cf.getUsername());
                    assertEquals("guest", cf.getRabbitConnectionFactory().getPassword());
                    assertEquals("/", cf.getVirtualHost());
                });
    }

    @Test
    void rabbitMqUrlEnvironmentOverridesDefaultAndParsesAllFields() {
        runner.withPropertyValues(
                        "spring.rabbitmq.addresses=${RABBITMQ_URL:amqp://guest:guest@localhost:5672/%2f}",
                        "RABBITMQ_URL=amqp://shopops:change-me-rabbitmq-password@rabbitmq:5672/%2f")
                .run(context -> {
                    CachingConnectionFactory cf = context.getBean(CachingConnectionFactory.class);
                    assertEquals("rabbitmq", cf.getHost());
                    assertEquals(5672, cf.getPort());
                    assertEquals("shopops", cf.getUsername());
                    assertEquals("change-me-rabbitmq-password",
                            cf.getRabbitConnectionFactory().getPassword());
                    assertEquals("/", cf.getVirtualHost());
                });
    }

    @Test
    void rabbitMqUrlTakesPriorityOverLegacyHostProperties() {
        runner.withPropertyValues(
                        "spring.rabbitmq.addresses=${RABBITMQ_URL:amqp://guest:guest@localhost:5672/%2f}",
                        "RABBITMQ_URL=amqp://shopops:url-pass@rabbitmq:5672/%2f",
                        "spring.rabbitmq.host=legacy-host",
                        "spring.rabbitmq.port=9999",
                        "spring.rabbitmq.username=legacy-user",
                        "spring.rabbitmq.password=legacy-pass",
                        "spring.rabbitmq.virtual-host=legacy-vhost")
                .run(context -> {
                    CachingConnectionFactory cf = context.getBean(CachingConnectionFactory.class);
                    assertEquals("rabbitmq", cf.getHost());
                    assertEquals(5672, cf.getPort());
                    assertEquals("shopops", cf.getUsername());
                    assertEquals("url-pass", cf.getRabbitConnectionFactory().getPassword());
                    assertEquals("/", cf.getVirtualHost());
                });
    }

    @Test
    void parserPercentDecodesCredentialsAndNonRootVhost() {
        RabbitConnectionDetails details = RabbitMqUrlParser.parse(
                "amqp://shopops:p%40ss%2B1@rabbitmq:5672/%2fshopops", null);
        assertEquals("shopops", details.getUsername());
        assertEquals("p@ss+1", details.getPassword());
        assertEquals("/shopops", details.getVirtualHost());
        assertEquals("rabbitmq", details.getAddresses().get(0).host());
        assertEquals(5672, details.getAddresses().get(0).port());
    }

    @Test
    void rabbitOutboxPublisherBeanUsesYmlExchangeAndAgentQueueDefaults() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(RabbitTemplate.class, () -> mock(RabbitTemplate.class))
                .withBean(AmqpAdmin.class, () -> mock(AmqpAdmin.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withUserConfiguration(RabbitOutboxPublisher.class)
                .run(context -> {
                    assertTrue(context.getBeanNamesForType(OutboxPublisher.class).length == 1);
                    RabbitOutboxPublisher publisher = context.getBean(RabbitOutboxPublisher.class);
                    assertEquals("shopops.events",
                            ReflectionTestUtils.getField(publisher, "exchangeName"));
                    assertEquals("shopops.agent.events",
                            ReflectionTestUtils.getField(publisher, "queueName"));
                    assertEquals("#", ReflectionTestUtils.getField(publisher, "routingKey"));
                });
    }
}
