package com.shopops.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

/**
 * Base class for integration tests. Starts MySQL 8 + Redis 7 (local images) once per JVM and
 * injects an ephemeral RSA test key pair (never committed) for T06 JWT signing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("shopops")
            .withUsername("shopops_java")
            .withPassword("test-only-password")
            .withUrlParam("allowPublicKeyRetrieval", "true")
            .withUrlParam("useSSL", "false")
            .withUrlParam("serverTimezone", "UTC");

    protected static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379)
            .withCommand("redis-server", "--save", "", "--appendonly", "no");

    private static final Path TEST_KEY_DIR;
    private static final Path TEST_PRIVATE_KEY;
    private static final Path TEST_PUBLIC_KEY;

    static {
        MYSQL.start();
        REDIS.start();
        try {
            TEST_KEY_DIR = Files.createTempDirectory("shopops-jwt-test-keys");
            TEST_PRIVATE_KEY = TEST_KEY_DIR.resolve("jwt-private.pem");
            TEST_PUBLIC_KEY = TEST_KEY_DIR.resolve("jwt-public.pem");
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keys = generator.generateKeyPair();
            writePem(TEST_PRIVATE_KEY, "PRIVATE KEY", keys.getPrivate().getEncoded());
            writePem(TEST_PUBLIC_KEY, "PUBLIC KEY", keys.getPublic().getEncoded());
            TEST_KEY_DIR.toFile().deleteOnExit();
            TEST_PRIVATE_KEY.toFile().deleteOnExit();
            TEST_PUBLIC_KEY.toFile().deleteOnExit();
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static void writePem(Path path, String label, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(der);
        String pem = "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n";
        Files.writeString(path, pem, StandardCharsets.US_ASCII);
    }

    @DynamicPropertySource
    static void testInfrastructureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("shopops.auth.redis-url", () -> "redis://" + REDIS.getHost() + ":"
                + REDIS.getMappedPort(6379) + "/0");
        registry.add("shopops.auth.private-key-path", TEST_PRIVATE_KEY::toString);
        registry.add("shopops.auth.public-key-path", TEST_PUBLIC_KEY::toString);
    }
}
