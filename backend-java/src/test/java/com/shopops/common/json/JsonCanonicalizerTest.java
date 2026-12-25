package com.shopops.common.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonCanonicalizerTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void canonicalizesObjectsArraysAndScalarsPerJcs() throws Exception {
        JsonNode node = mapper.readTree("{\"b\":2,\"a\":[1,true,null,\"x\\ny\"],\"nested\":{\"z\":0,\"a\":-3}}");
        assertEquals("{\"a\":[1,true,null,\"x\\ny\"],\"b\":2,\"nested\":{\"a\":-3,\"z\":0}}",
                JsonCanonicalizer.canonicalize(node));
        assertEquals("{\"a\":0}", JsonCanonicalizer.canonicalize(
                mapper.readTree("{\"a\":\"\\u0000\"}".replace("\"\\u0000\"", "0"))));
    }

    @Test
    void sortsKeysByUtf16CodeUnits() throws Exception {
        JsonNode node = mapper.readTree("{\"\\ue000\":1,\"\\ud83d\\ude00\":2,\"a\":3}");
        String canonical = JsonCanonicalizer.canonicalize(node);
        assertEquals("{\"a\":3,\"\uD83D\uDE00\":2,\"\uE000\":1}", canonical);
    }

    @Test
    void escapesControlCharactersAndKeepsUnicodeLiteral() throws Exception {
        JsonNode node = mapper.readTree("{\"s\":\"a\\\"b\\\\c\\b\\t\\n\\f\\r\\u0001中文\"}");
        assertEquals("{\"s\":\"a\\\"b\\\\c\\b\\t\\n\\f\\r\\u0001中文\"}",
                JsonCanonicalizer.canonicalize(node));
    }

    @Test
    void rejectsFloatingPointUnpairedSurrogatesAndDuplicateKeys() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> JsonCanonicalizer.canonicalize(mapper.readTree("{\"a\":1.5}")));
        assertThrows(IllegalArgumentException.class,
                () -> JsonCanonicalizer.canonicalize(TextNode.valueOf("\ud800")));
        assertThrows(IllegalArgumentException.class,
                () -> JsonCanonicalizer.readStrict("{\"a\":1,\"a\":2}"));
    }

    @Test
    void hashesUtf8CanonicalJson() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                JsonCanonicalizer.sha256Hex(""));
        String hash = JsonCanonicalizer.sha256Hex("{\"a\":1,\"b\":2}");
        assertEquals(64, hash.length());
        assertTrue(hash.matches("^[0-9a-f]{64}$"));
    }
}
