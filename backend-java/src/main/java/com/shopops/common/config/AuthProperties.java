package com.shopops.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * T06 authentication configuration (D17/D18). Values are bound from shopops.auth.* and env vars
 * documented in backend-java/README.md. Never log key paths' contents or token values.
 */
@Component
@ConfigurationProperties(prefix = "shopops.auth")
public class AuthProperties {
    private String environment = "dev";
    private String issuer = "shopops";
    private String audience = "shopops-api";
    private String privateKeyPath = "deploy/secrets/jwt-private.pem";
    private String publicKeyPath = "deploy/secrets/jwt-public.pem";
    private long accessTokenTtlSeconds = 900;
    private int refreshTokenTtlDays = 7;
    private int bcryptCost = 12;
    private String redisUrl = "redis://localhost:6379/0";
    private Cookie cookie = new Cookie();
    private RateLimit rateLimit = new RateLimit();

    public String getEnvironment() { return environment; }
    public void setEnvironment(String environment) { this.environment = environment; }
    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public String getAudience() { return audience; }
    public void setAudience(String audience) { this.audience = audience; }
    public String getPrivateKeyPath() { return privateKeyPath; }
    public void setPrivateKeyPath(String privateKeyPath) { this.privateKeyPath = privateKeyPath; }
    public String getPublicKeyPath() { return publicKeyPath; }
    public void setPublicKeyPath(String publicKeyPath) { this.publicKeyPath = publicKeyPath; }
    public long getAccessTokenTtlSeconds() { return accessTokenTtlSeconds; }
    public void setAccessTokenTtlSeconds(long accessTokenTtlSeconds) { this.accessTokenTtlSeconds = accessTokenTtlSeconds; }
    public int getRefreshTokenTtlDays() { return refreshTokenTtlDays; }
    public void setRefreshTokenTtlDays(int refreshTokenTtlDays) { this.refreshTokenTtlDays = refreshTokenTtlDays; }
    public int getBcryptCost() { return bcryptCost; }
    public void setBcryptCost(int bcryptCost) { this.bcryptCost = bcryptCost; }
    public String getRedisUrl() { return redisUrl; }
    public void setRedisUrl(String redisUrl) { this.redisUrl = redisUrl; }
    public Cookie getCookie() { return cookie; }
    public void setCookie(Cookie cookie) { this.cookie = cookie; }
    public RateLimit getRateLimit() { return rateLimit; }
    public void setRateLimit(RateLimit rateLimit) { this.rateLimit = rateLimit; }

    public static class Cookie {
        private String name = "shopops_refresh_token";
        private String path = "/api/auth";
        private String sameSite = "Lax";
        private Boolean secure;

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
        public String getSameSite() { return sameSite; }
        public void setSameSite(String sameSite) { this.sameSite = sameSite; }
        public Boolean getSecure() { return secure; }
        public void setSecure(Boolean secure) { this.secure = secure; }
    }

    public static class RateLimit {
        private int loginUsernameMaxFailures = 5;
        private int loginUsernameWindowSeconds = 900;
        private int loginIpMaxFailures = 20;
        private int loginIpWindowSeconds = 900;
        private int registerIpMaxRequests = 5;
        private int registerIpWindowSeconds = 3600;
        private int refreshIpMaxRequests = 60;
        private int refreshIpWindowSeconds = 60;

        public int getLoginUsernameMaxFailures() { return loginUsernameMaxFailures; }
        public void setLoginUsernameMaxFailures(int v) { this.loginUsernameMaxFailures = v; }
        public int getLoginUsernameWindowSeconds() { return loginUsernameWindowSeconds; }
        public void setLoginUsernameWindowSeconds(int v) { this.loginUsernameWindowSeconds = v; }
        public int getLoginIpMaxFailures() { return loginIpMaxFailures; }
        public void setLoginIpMaxFailures(int v) { this.loginIpMaxFailures = v; }
        public int getLoginIpWindowSeconds() { return loginIpWindowSeconds; }
        public void setLoginIpWindowSeconds(int v) { this.loginIpWindowSeconds = v; }
        public int getRegisterIpMaxRequests() { return registerIpMaxRequests; }
        public void setRegisterIpMaxRequests(int v) { this.registerIpMaxRequests = v; }
        public int getRegisterIpWindowSeconds() { return registerIpWindowSeconds; }
        public void setRegisterIpWindowSeconds(int v) { this.registerIpWindowSeconds = v; }
        public int getRefreshIpMaxRequests() { return refreshIpMaxRequests; }
        public void setRefreshIpMaxRequests(int v) { this.refreshIpMaxRequests = v; }
        public int getRefreshIpWindowSeconds() { return refreshIpWindowSeconds; }
        public void setRefreshIpWindowSeconds(int v) { this.refreshIpWindowSeconds = v; }
    }
}
