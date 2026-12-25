package com.shopops.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.approval.service.ActionParamsSchemaValidator;
import com.shopops.approval.service.ActionRegistry;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionRegistryParityTest {
    @Test
    void bundledActionRegistrySnapshotMatchesSpec() throws Exception {
        Path spec = Path.of("..", "specs", "actions", "action-registry.json");
        assertTrue(Files.exists(spec), "specs/actions/action-registry.json must exist");
        try (var bundled = getClass().getClassLoader()
                .getResourceAsStream("contract/action-registry.json")) {
            assertTrue(bundled != null, "classpath contract/action-registry.json missing");
            assertArrayEquals(Files.readAllBytes(spec), bundled.readAllBytes(),
                    "backend-java/src/main/resources/contract/action-registry.json must match spec");
        }
    }

    @Test
    void registryLoadsAllActionsAndSupportedSchemas() {
        ActionRegistry registry = new ActionRegistry(new ObjectMapper(),
                new ActionParamsSchemaValidator());
        assertEquals(29, registry.actions().size());
        assertFalse(registry.directActions().isEmpty());
        var publish = registry.require("PUBLISH_PRODUCT");
        assertEquals("APPROVAL", publish.mode());
        assertEquals("product", publish.bizType());
        assertEquals(java.util.List.of("version_no", "expected_version"),
                publish.prehookInjectedFields());
        assertEquals("HIGH", ActionRegistry.riskLevel(publish.mode()));
        var confirm = registry.require("MARK_ORDER_RISK");
        assertEquals("CONFIRMATION", confirm.mode());
        assertEquals("MEDIUM", ActionRegistry.riskLevel(confirm.mode()));
        assertTrue(registry.find("UNKNOWN_ACTION").isEmpty());
    }
}
