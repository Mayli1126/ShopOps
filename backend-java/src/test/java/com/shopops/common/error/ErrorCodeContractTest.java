package com.shopops.common.error;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorCodeContractTest {

    private static Path contractPath() {
        Path fromModule = Path.of("..", "specs", "errors", "error-codes.json");
        return Files.exists(fromModule) ? fromModule : Path.of("specs", "errors", "error-codes.json");
    }

    @Test
    void enumMatchesFrozenErrorCodeContract() throws Exception {
        Path path = contractPath();
        assertTrue(Files.exists(path), "specs/errors/error-codes.json must exist");
        JsonNode root = new ObjectMapper().readTree(Files.readString(path));
        JsonNode codes = root.path("codes");
        assertEquals(62, codes.size());
        assertEquals(62, ErrorCode.values().length);

        Map<String, JsonNode> byCode = new HashMap<>();
        for (JsonNode node : codes) {
            byCode.put(node.path("code").asText(), node);
        }

        for (ErrorCode errorCode : ErrorCode.values()) {
            JsonNode contract = byCode.get(errorCode.code());
            assertNotNull(contract, "missing contract code: " + errorCode.code());
            assertEquals(contract.path("code").asText(), errorCode.code());
            assertEquals(contract.path("group").asText(), errorCode.group());
            assertEquals(contract.path("http_status").get(0).asInt(), errorCode.httpStatus());
            assertEquals(contract.path("description").asText(), errorCode.description());
        }

        assertEquals(501, ErrorCode.NOT_IMPLEMENTED.httpStatus());
        assertEquals(404, ErrorCode.PRODUCT_NOT_ONLINE.httpStatus());
        assertEquals("VALIDATION_ERROR", ErrorCode.fromCode("VALIDATION_ERROR").code());
    }
}
