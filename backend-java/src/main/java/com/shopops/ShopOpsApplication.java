package com.shopops;

import com.shopops.seed.SeedCliConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.Arrays;

@SpringBootApplication
public class ShopOpsApplication {

    public static void main(String[] args) {
        if (args.length > 0 && "--seed".equals(args[0])) {
            SeedCliConfiguration.runSeedCli(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        SpringApplication.run(ShopOpsApplication.class, args);
    }
}
