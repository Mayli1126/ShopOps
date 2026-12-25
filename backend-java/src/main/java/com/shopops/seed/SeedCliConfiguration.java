package com.shopops.seed;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Minimal non-web Spring context for `java -jar app.jar --seed` (profile "seed").
 * Kept separate from the HTTP application so CLI seeding does not start Undertow or Spring Security.
 */
@Configuration
@EnableAutoConfiguration
@ComponentScan(basePackages = "com.shopops.seed")
@Profile("seed")
public class SeedCliConfiguration {
    public static void runSeedCli(String[] args) {
        SpringApplication application = new SpringApplication(SeedCliConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setAdditionalProfiles("seed");
        application.run(args);
    }
}
