# backend-java (T02 skeleton + T05 base seed)

Java 21 + Spring Boot 3.3.5 modular-monolith skeleton for ShopOps (implementation doc §2.7).
Business features are implemented in later tasks (T06+); T02 provides the technical foundation and
T05 adds deterministic base seed data. T05 does not implement T06+ business APIs.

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

## T05 base seed

T05 seeds deterministic DEMO base data into `shopops` after Flyway migration. It does **not** generate
orders, ads, tickets, anomalies or the T19 simulator dataset, and it does not implement T06+ APIs.

### Command (Compose environment)

1. Rebuild/start core services (the new seed classes/resources are packaged into the backend image):

   ```bash
   docker compose --profile core up -d --build
   scripts/healthcheck core
   ```

2. Set the demo-account password in your shell and run the seed entry (never commit the value):

   ```bash
   export SHOPOPS_SEED_PASSWORD='<choose a local non-placeholder password>'
   scripts/seed-base
   ```

   `scripts/seed-base` runs `docker compose --profile core run --rm -T -e SHOPOPS_SEED_PASSWORD backend-java --seed`
   (the password is passed through the environment, not printed or stored in files). Running the command a
   second time is idempotent: all entities report `created=0` and existing rows are preserved.

   `SHOPOPS_SEED_PASSWORD` is required and must not be a `change-me*`/`replace-me*` placeholder. It is only
   used in-process to compute BCrypt(cost=12) hashes for newly created accounts. It is never written to
   source, docs, logs or summaries. Re-running the seed does **not** rewrite existing password hashes
   (changing the env var does not rotate existing demo account passwords).

3. Optional overrides (defaults are the documented T05 scope):

   | Env var | Default | Meaning |
   |---|---|---|
   | `SHOPOPS_SEED_VERSION` | `t05-base-v1` | `stores.seed_version` and `product_versions.snapshot_json` metadata |
   | `SHOPOPS_SEED_RANDOM_SEED` | `20261225` | Deterministic PRNG master seed |
   | `SHOPOPS_SEED_STORE_COUNT` | `3` | DEMO store count |
   | `SHOPOPS_SEED_PRODUCTS_PER_STORE` | `100` | Products per store (300 products total) |
   | `SHOPOPS_SEED_MIN_SKUS_PER_PRODUCT` | `1` | Min SKU per product |
   | `SHOPOPS_SEED_MAX_SKUS_PER_PRODUCT` | `5` | Max SKU per product |
   | `SHOPOPS_SEED_BCRYPT_COST` | `12` | BCrypt cost (12-16 accepted) |

   `SHOPOPS_ENV` must be `dev`, `test` or `demo`; seeding is refused in other environments.

### Seeded base data (default scope)

- 1 platform admin (`platform_admin`, `PLATFORM_ADMIN`, no store membership).
- 3 `stores(store_type=DEMO)`: `演示店铺 01 · 星河优选`, `演示店铺 02 · 青禾生活`, `演示店铺 03 · 云帆数码`.
- Per store: 1 `STORE_ADMIN` (owner), 1 `OPS`, 1 `CS`, 1 `APPROVER` via `store_members` (12 rows total).
  Usernames: `demo_s{1..3}_{admin|ops|cs|approver}`.
- 3 independent platform-level consumer accounts (`demo_s{1..3}_consumer`) with **no** `store_members`
  rows; consumers are not bound to a store and may browse/order in any DEMO store once T06+ APIs exist.
  Total users = 16.
- 30 platform categories (6 roots + 24 leaves, two levels, no cycles).
- 300 products (100 per store) and 900 SKUs (300 per store; 1-5 per product; total in 300-1500).
  Products are `ONLINE`, `compliance_status=PASS`, `risk_level=NONE`, `current_version_no=1`; each has a
  `product_versions` v1 snapshot (`source=CREATE`) containing `seed_meta` (`seed_source`/`seed_version`).
- Per SKU: one `inventory` row (`reserved=0`, `locked=0`), one `SEED_INIT` `inventory_logs` row
  (`biz_type=SEED_INIT`, `source=SEED`, `change_type=SEED_INIT`) and one `inventory_policies` row using the
  `INVENTORY` defaults from `seed/config-defaults.json`.
- Per store: 13 `store_configs` rows (39 total) covering all 66 config keys from the bundled snapshot of
  `specs/config/config-defaults.json`; `SeedConfigDefaultsParityTest` guards the snapshot against drift.
- Local placeholder images live in `static/seed/placeholders/*.svg`; `products.images_json` stores local
  relative paths only (HTTP exposure is T07 work; T05 does not change Nginx/frontend).
- Data provenance, licenses, field mapping and generation parameters: `docs/data-sources.md`.

### Validation

```bash
cd backend-java && ./mvnw -q test
cd .. && python scripts/check-contracts
```

Tests cover deterministic generation, config-defaults parity, BCrypt hashing, fresh-seed invariants
(3 DEMO stores, exact role coverage, global consumers without store bindings, 300 products, 900 SKUs,
inventory/log/policy/config coverage, no PII patterns), rerun idempotency, fixed-seed reproducibility,
and rollback/conflict behavior. The seed validator runs inside the seed transaction and rolls back on
any invariant failure.

