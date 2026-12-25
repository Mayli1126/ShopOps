package com.shopops.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopops.approval.service.ActionParamsSchemaValidator;
import com.shopops.common.error.ApiException;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionParamsSchemaValidatorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ActionParamsSchemaValidator validator = new ActionParamsSchemaValidator();

    @Test
    void validatesRegistrySchemaSubset() throws Exception {
        JsonNode schema = mapper.readTree("""
                {
                  "type":"object",
                  "additionalProperties":false,
                  "required":["id","count","items","mode"],
                  "minProperties":4,
                  "properties":{
                    "id":{"type":"string","format":"uuid"},
                    "count":{"type":"integer","minimum":1},
                    "mode":{"type":"string","enum":["A","B"]},
                    "code":{"type":"string","pattern":"^[a-f0-9]{4}$"},
                    "note":{"type":["string","null"]},
                    "items":{"type":"array","minItems":1,"items":{"type":"object","additionalProperties":true}},
                    "when":{"type":"string","format":"date-time"}
                  },
                  "allOf":[{
                    "if":{"required":["code"],"properties":{"code":{"type":"string"}}},
                    "then":{"required":["note"]}
                  }]
                }
                """);
        validator.validateSchema(schema, "test");
        assertDoesNotThrow(() -> validator.validateOrThrow(schema, mapper.readTree("""
                {"id":"11111111-1111-1111-1111-111111111111","count":2,"mode":"A",
                 "items":[{"a":1}],"code":"abcd","note":null,
                 "when":"2026-12-25T10:00:00Z"}
                """), Set.of(), "params"));
        assertValidationError(schema, """
                {"id":"bad","count":2,"mode":"A","items":[{}]}
                """, "params.id");
        assertValidationError(schema, """
                {"id":"11111111-1111-1111-1111-111111111111","count":0,"mode":"A","items":[{}]}
                """, "params.count");
        assertValidationError(schema, """
                {"id":"11111111-1111-1111-1111-111111111111","count":2,"mode":"C","items":[{}]}
                """, "params.mode");
        assertValidationError(schema, """
                {"id":"11111111-1111-1111-1111-111111111111","count":2,"mode":"A","items":[]}
                """, "params.items");
        assertValidationError(schema, """
                {"id":"11111111-1111-1111-1111-111111111111","count":2,"mode":"A",
                 "items":[{}],"code":"abcd"}
                """, "params.note");
        assertValidationError(schema, """
                {"id":"11111111-1111-1111-1111-111111111111","count":2,"mode":"A",
                 "items":[{}],"unknown":1}
                """, "params.unknown");
    }

    @Test
    void allowsOmittedInjectedFieldsForRawParamsOnly() throws Exception {
        JsonNode schema = mapper.readTree("""
                {"type":"object","additionalProperties":false,
                 "required":["id","expected_version"],
                 "properties":{"id":{"type":"string","format":"uuid"},
                               "expected_version":{"type":"integer","minimum":0}}}
                """);
        JsonNode raw = mapper.readTree("{\"id\":\"11111111-1111-1111-1111-111111111111\"}");
        assertDoesNotThrow(() -> validator.validateOrThrow(schema, raw, Set.of("expected_version"), "params"));
        ApiException ex = assertThrows(ApiException.class,
                () -> validator.validateOrThrow(schema, raw, Set.of(), "params"));
        assertTrue(String.valueOf(ex.getDetails().get("field")).contains("expected_version"));
    }

    @Test
    void rejectsUnsupportedKeywordAtStartup() throws Exception {
        JsonNode schema = mapper.readTree("""
                {"type":"object","oneOf":[{"type":"object"}]}
                """);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> validator.validateSchema(schema, "test"));
        assertTrue(ex.getMessage().contains("Unsupported params_schema keyword"));
    }

    private void assertValidationError(JsonNode schema, String json, String field) throws Exception {
        ApiException ex = assertThrows(ApiException.class,
                () -> validator.validateOrThrow(schema, mapper.readTree(json), Set.of(), "params"));
        assertEquals("VALIDATION_ERROR", ex.getErrorCode().code());
        assertEquals(field, String.valueOf(ex.getDetails().get("field")));
    }
}
