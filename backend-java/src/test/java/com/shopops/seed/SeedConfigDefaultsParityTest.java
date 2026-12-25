package com.shopops.seed;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedConfigDefaultsParityTest {
    @Test
    void bundledConfigDefaultsSnapshotMatchesSpec() throws Exception {
        Path spec = Path.of("..", "specs", "config", "config-defaults.json");
        assertTrue(Files.exists(spec), "specs/config/config-defaults.json must exist in repository");
        try (var bundled = getClass().getClassLoader().getResourceAsStream("seed/config-defaults.json")) {
            assertTrue(bundled != null, "classpath seed/config-defaults.json missing");
            assertArrayEquals(Files.readAllBytes(spec), bundled.readAllBytes(),
                    "backend-java/src/main/resources/seed/config-defaults.json must match specs/config/config-defaults.json");
        }
    }
}
