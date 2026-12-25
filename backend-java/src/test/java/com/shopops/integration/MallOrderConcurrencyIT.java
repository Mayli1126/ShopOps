package com.shopops.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.OrderTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MallOrderConcurrencyIT extends OrderTestBase {

    @Test
    void concurrentOrdersDoNotOversell() throws Exception {
        String store = newStore("Concurrency Store");
        String category = newCategory("Concurrency Category");
        setOrderConfig(store, 5, 1000, 9900);
        ProductSku product = newOnlineProduct(store, category, "Concurrency Product", 1000, 5);

        List<TestUser> users = new ArrayList<>();
        List<String> addresses = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            TestUser user = newUser("conc_" + i);
            users.add(user);
            addresses.add(insertAddress(user.id(), "Conc " + i, "13800138" + String.format("%03d", i),
                    "concurrency detail " + i));
            addCartItemDirect(user.id(), store, product.skuId(), 1);
        }

        ExecutorService executor = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < users.size(); i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    TestUser user = users.get(index);
                    HttpHeaders headers = TestHttpSupport.headers(
                            TestHttpSupport.uniqueIp(), user.token(), null, null);
                    headers.set("Idempotency-Key", "conc-" + index + "-" + user.id().substring(0, 8));
                    return TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                            TestHttpSupport.map("store_id", store, "address_id", addresses.get(index)),
                            headers);
                }));
            }
            start.countDown();
            int success = 0;
            int insufficient = 0;
            Set<String> orderIds = new HashSet<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                int status = response.getStatusCode().value();
                if (status == 201) {
                    success++;
                    orderIds.add(response.getBody().path("data").path("id").asText());
                } else if (status == 409
                        && "INVENTORY_INSUFFICIENT".equals(response.getBody().path("code").asText())) {
                    insufficient++;
                } else {
                    throw new AssertionError("Unexpected concurrent order response: " + status
                            + " " + response.getBody());
                }
            }
            assertEquals(5, success);
            assertEquals(15, insufficient);
            assertEquals(5, orderIds.size());
            assertEquals(5, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));
            assertEquals(5, count("SELECT COUNT(*) FROM order_items WHERE store_id = ?", store));
            assertEquals(5, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                    + "AND change_type = 'ORDER_RESERVE'", store));
            assertEquals(5, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.created'", store));
            Map<String, Object> inv = jdbcTemplate.queryForMap(
                    "SELECT on_hand, reserved, locked FROM inventory WHERE sku_id = ?", product.skuId());
            assertEquals(5L, ((Number) inv.get("on_hand")).longValue());
            assertEquals(5L, ((Number) inv.get("reserved")).longValue());
            assertEquals(0L, ((Number) inv.get("locked")).longValue());
            Integer negative = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM inventory WHERE on_hand < 0 OR reserved < 0 OR locked < 0 "
                            + "OR on_hand - reserved - locked < 0", Integer.class);
            assertEquals(0, negative);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentSameIdempotencyKeyCreatesSingleOrder() throws Exception {
        TestUser user = newUser("conc_idem");
        String store = newStore("Concurrency Idem Store");
        String category = newCategory("Concurrency Idem Category");
        setOrderConfig(store, 5, 1000, 9900);
        ProductSku product = newOnlineProduct(store, category, "Concurrency Idem Product", 1200, 5);
        String address = insertAddress(user.id(), "Idem Conc", "13800138030", "idem concurrency");
        addCartItemDirect(user.id(), store, product.skuId(), 1);
        String key = "same-key-" + user.id().substring(0, 8);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    HttpHeaders headers = TestHttpSupport.headers(
                            TestHttpSupport.uniqueIp(), user.token(), null, null);
                    headers.set("Idempotency-Key", key);
                    return TestHttpSupport.post(restTemplate, url("/api/mall/orders"),
                            TestHttpSupport.map("store_id", store, "address_id", address), headers);
                }));
            }
            start.countDown();
            int success = 0;
            int inProgress = 0;
            Set<String> ids = new HashSet<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(30, TimeUnit.SECONDS);
                if (response.getStatusCode().value() == 201) {
                    success++;
                    ids.add(response.getBody().path("data").path("id").asText());
                } else if (response.getStatusCode().value() == 409
                        && "REQUEST_IN_PROGRESS".equals(response.getBody().path("code").asText())) {
                    inProgress++;
                } else {
                    throw new AssertionError("Unexpected response: " + response.getStatusCode()
                            + " " + response.getBody());
                }
            }
            assertTrue(success >= 1, "at least one request should create/replay order");
            assertEquals(2, success + inProgress);
            assertEquals(1, ids.size());
            assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE store_id = ?", store));
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_logs WHERE store_id = ? "
                    + "AND change_type = 'ORDER_RESERVE'", store));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE store_id = ? "
                    + "AND event_type = 'order.created'", store));
            assertEquals(1L, ((Number) jdbcTemplate.queryForObject(
                    "SELECT reserved FROM inventory WHERE sku_id = ?", Long.class,
                    product.skuId())).longValue());
        } finally {
            executor.shutdownNow();
        }
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
