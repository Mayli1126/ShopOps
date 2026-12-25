package com.shopops.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.shopops.support.AuthTestBase;
import com.shopops.support.TestHttpSupport;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class SecurityPrivacyIntegrationTest extends AuthTestBase {

    @Test
    void logsResponsesAndAuditNeverContainPasswordsTokensOrKeys() {
        Logger logger = (Logger) LoggerFactory.getLogger("com.shopops");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            RegisteredUser user = register("privacy", PASSWORD);
            ResponseEntity<JsonNode> failedLogin = TestHttpSupport.post(restTemplate, url("/api/auth/login"),
                    TestHttpSupport.map("username", user.username(), "password", "wrong-password-123"),
                    TestHttpSupport.headers(TestHttpSupport.uniqueIp(), null, null, null));
            assertEquals(401, failedLogin.getStatusCode().value());
            Session session = login(user.username(), PASSWORD);
            ResponseEntity<JsonNode> refreshed = refresh(session.refreshRaw(), "http://localhost",
                    TestHttpSupport.uniqueIp());
            assertEquals(200, refreshed.getStatusCode().value());
            TestHttpSupport.CookieInfo rotated = TestHttpSupport.parseCookie(TestHttpSupport.setCookie(refreshed));
            assertNotNull(rotated);
            HttpHeaders logoutHeaders = TestHttpSupport.headers(TestHttpSupport.uniqueIp(), session.accessToken(),
                    "http://localhost", null);
            logoutHeaders.set(HttpHeaders.COOKIE, "shopops_refresh_token=" + rotated.value());
            ResponseEntity<JsonNode> logout = TestHttpSupport.post(restTemplate, url("/api/auth/logout"),
                    null, logoutHeaders);
            assertEquals(200, logout.getStatusCode().value());

            String logs = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.joining("\n"));
            assertEquals(false, logs.contains(PASSWORD), "raw password leaked to logs");
            assertEquals(false, logs.contains("wrong-password-123"));
            assertEquals(false, logs.contains(session.refreshRaw()), "refresh token leaked to logs");
            assertEquals(false, logs.contains(rotated.value()), "rotated refresh token leaked to logs");
            assertEquals(false, logs.contains(session.accessToken()), "access token leaked to logs");
            assertEquals(false, logs.contains("BEGIN PRIVATE KEY"));

            String auditJson = String.join("\n", jdbcTemplate.queryForList(
                    "SELECT CONCAT(before_json, after_json) FROM audit_logs", String.class));
            assertFalse(auditJson.contains(PASSWORD));
            assertFalse(auditJson.contains("wrong-password-123"));
            assertFalse(auditJson.contains(session.refreshRaw()));
            assertFalse(auditJson.contains(session.accessToken()));

            String responseJson = String.join("\n",
                    session.response().getBody().toString(),
                    refreshed.getBody().toString(),
                    logout.getBody().toString());
            assertFalse(responseJson.contains(PASSWORD));
            assertFalse(responseJson.contains(session.refreshRaw()));
            assertFalse(responseJson.contains(rotated.value()));
            assertFalse(responseJson.contains("refresh_token"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
