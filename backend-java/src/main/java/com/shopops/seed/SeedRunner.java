package com.shopops.seed;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * CLI runner active only under the "seed" profile. Prints a safe summary; failures propagate so
 * the process exits non-zero. Never prints the seed password or password hashes.
 */
@Component
@Profile("seed")
public class SeedRunner implements ApplicationRunner {
    private final SeedService seedService;
    private final SeedProperties properties;
    private final Environment environment;

    public SeedRunner(SeedService seedService, SeedProperties properties, Environment environment) {
        this.seedService = seedService;
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        String env = environment.getProperty("SHOPOPS_ENV",
                environment.getProperty("shopops.env", "dev"));
        SeedRequest request = SeedRequest.fromProperties(properties, env);
        SeedSummary summary = seedService.execute(request);
        System.out.println(summary.toDisplayString());
    }
}
