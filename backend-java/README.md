# backend-java (T02 skeleton)

Java 21 + Spring Boot 3.3.5 modular-monolith skeleton for ShopOps (implementation doc §2.7).
Business features are implemented in later tasks (T06+); T02 provides only the technical foundation.

## Included

- Package skeleton: `com.shopops.{auth,store,catalog,inventory,order,payment,logistics,aftersales,promotion,ad,support,anomaly,approval,audit,internal,evalfixture,common}`.
- Unified `ApiResponse` / `ErrorResponse` envelope, 62-code `ErrorCode` enum aligned with `specs/errors/error-codes.json`, `ApiException`, `GlobalExceptionHandler`.
- `X-Trace-Id` / `X-Request-Id` filter with MDC propagation and `TraceContextHolder`; `PageQuery`/`PageResult`.
- Flyway baseline `V1__baseline.sql` converted from frozen `specs/db/shopops.draft.sql` (53 `shopops` tables, no `shopops_agent` tables).
- MyBatis-Plus pagination plugin, `BaseEntity`/`MetaObjectHandler`, and base mapper/service for `audit_logs`, `outbox_events`, `processed_events`, `idempotency_records`.
- Spring Security skeleton: health/docs permitAll, other paths `denyAll` until T06 JWT/RBAC; unified 401/403 envelope; security headers and CORS property skeleton.
- Public health endpoints: `/actuator/health` and `/api/ops/health` (envelope); springdoc `/v3/api-docs` (OpenAPI 3.1) with title `ShopOps Java API` / version `2.1`.
- Embedded servlet container: Undertow. T01 Nginx location blocks set location-level proxy headers without re-setting `Host`, so the gateway sends `Host: backend_java_upstream`; Tomcat 10.1 rejects underscores in Host while Undertow accepts it. T02 is not allowed to modify `deploy/nginx/**`; the gateway Host header should be fixed in a later infra cleanup and this note removed if switching back to Tomcat.
- Testcontainers MySQL 8 integration tests using the local `mysql:8.0` image.

## Run tests

Requires Docker (Testcontainers MySQL 8). From `backend-java/`:

```bash
./mvnw -q test
```

## Run in Compose (from repository root)

```bash
docker compose --profile core up -d --build
scripts/healthcheck core
```

Environment variables read by `application.yml`:

- `SHOPOPS_BUSINESS_DB_URL`
- `SHOPOPS_JAVA_DB_USER`
- `SHOPOPS_JAVA_DB_PASSWORD`
- `PORT` (default 8080)
- `CORS_ALLOW_ORIGINS` (default `http://localhost`)
- `LOG_LEVEL` (default `INFO`)

No real secrets are stored in this module. T02 does not claim any business acceptance item is complete.
