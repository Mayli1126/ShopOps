# backend-java (T02 skeleton + T05 base seed + T06 auth/RBAC/stores)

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

## T06 auth / RBAC / store

Implemented endpoints (contract: `specs/openapi/shopops-java.json`):

- `POST /api/auth/register`, `POST /api/auth/login`, `POST /api/auth/refresh`,
  `POST /api/auth/logout`, `GET /api/auth/me`, `GET /api/auth/jwks`
- `GET/POST /api/stores`, `GET/PATCH /api/stores/{storeId}`,
  `GET/POST /api/stores/{storeId}/members`,
  `PATCH/DELETE /api/stores/{storeId}/members/{userId}`
- `POST /api/internal/authz/check` (service-token only)

### JWT keys (local development)

JWT uses RS256, 15-minute access tokens with `sub/jti/platform_role/iss/aud/exp` and no store
roles. Keys are read from `JWT_PRIVATE_KEY_PATH` and `JWT_PUBLIC_KEY_PATH` (defaults
`deploy/secrets/jwt-private.pem` / `jwt-public.pem`). Startup fails fast if either file is
missing, malformed, weaker than 2048 bits, or mismatched. Never commit private keys.

Generate disposable local keys from the repository root:

```bash
mkdir -p deploy/secrets
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out deploy/secrets/jwt-private.pem
openssl rsa -in deploy/secrets/jwt-private.pem -pubout -out deploy/secrets/jwt-public.pem
```

`GET /api/auth/jwks` exposes only the public JWK (`kty/use/alg/kid/n/e`); `kid` is the RFC 7638
public-key thumbprint (stable across restarts with the same key). Tests generate an ephemeral
RSA key pair in the JVM and never use committed keys.

### Refresh cookie (D17)

- Cookie name `shopops_refresh_token`; attributes `HttpOnly; SameSite=Lax; Path=/api/auth;
  Max-Age=604800`; `Secure` is enabled in production and can be disabled for local HTTP dev/test
  via `AUTH_COOKIE_SECURE=false` (or default `dev/test` environment).
- Login/refresh response bodies contain only `access_token/token_type/expires_in`; the opaque
  256-bit refresh token is sent only via `Set-Cookie`. Refresh reads only the cookie (no body;
  any body is ignored) and rotates both DB hash and cookie atomically. Logout revokes the current
  session (if the cookie matches) and always clears the cookie with `Max-Age=0`.
- `auth_sessions` stores only the SHA-256 hash of the refresh token; raw tokens/passwords/cookies
  are never logged or written to audit. Access tokens remain valid until their short TTL after
  logout; every `/api/ops/**` request re-checks live user/member/store status.
- `/api/auth/refresh` and `/api/auth/logout` validate `Origin` (then `Referer`) against
  `CORS_ALLOW_ORIGINS` (default dev: `http://localhost,http://127.0.0.1`; production: exact
  frontend origin). Missing Origin/Referer is allowed for non-browser clients; mismatches and
  `Origin: null` are rejected (refresh `401 UNAUTHORIZED`, logout `403 FORBIDDEN`).
- Frontend must use same-origin deployment (Nginx `/api` proxy) with `credentials: 'same-origin'`;
  JS never reads the refresh cookie and does not persist refresh tokens in localStorage.

### Member/store boundaries (D16/D18)

- `STORE_ADMIN` has all store business permissions; `OPS`/`CS`/`APPROVER` keep §7.6 boundaries;
  `APPROVAL` cannot be decided by its requester; `PLATFORM_ADMIN` has no store business permission
  and cannot create/join stores or approve store actions.
- `POST /api/stores` creates `store_type=REAL`; creator is owner and `STORE_ADMIN`. There is no
  owner transfer in v1: `owner_id` is immutable and the owner cannot be removed, disabled or have
  its role changed even if another `STORE_ADMIN` exists. At least one active `STORE_ADMIN` must
  remain. `DELETE` soft-disables (`status=DISABLED`), takes effect immediately for `X-Store-Id`.
- One member has one role; duplicate/self member writes and last-admin protection return `409
  STATE_CONFLICT` (details include `reason`). All member writes require `STORE_ADMIN`; reads are
  allowed to any active store member.
- `/api/ops/**` requires `X-Store-Id` and live active membership; `/api/ops/health` and
  `/api/ops/simulator/**` follow D9 exemptions. Non-members and non-existent stores both return
  `403 CROSS_STORE_ACCESS` with audit (`00000000-0000-0000-0000-000000000000` sentinel for
  global auth audit rows).
- `Permission` enum values accepted by `/api/internal/authz/check`: `STORE_READ`, `STORE_UPDATE`,
  `STORE_MEMBER_READ`, `STORE_MEMBER_MANAGE`, `STORE_CONFIG_READ`, `STORE_CONFIG_WRITE`,
  `AUDIT_READ`, `OPS_READ`, `DRAFT_WRITE`, `HIGH_RISK_PROPOSE`, `REFUND_COMPENSATION_PROPOSE`,
  `APPROVAL_DECIDE`, `CONFIRMATION_DECIDE`, `SUPPORT_HANDLE`. Empty `permission` checks active
  membership only.

### Auth config and rate limits

Environment variables / `shopops.auth.*` properties: `JWT_ISSUER`, `JWT_AUDIENCE`,
`JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH`, `REFRESH_TOKEN_TTL_DAYS`,
`AUTH_COOKIE_SECURE`, `SERVICE_TOKEN`, `REDIS_URL`, `CORS_ALLOW_ORIGINS`.
Passwords use BCrypt cost 12 (8-72 bytes at registration). Default rate limits: login failures
5/15min per username and 20/15min per IP; registration 5/hour per IP; refresh 60/min per IP.
Redis uses atomic Lua counters with hashed keys; if Redis is unavailable a bounded in-memory
fallback enforces the same limits and fails closed when saturated (never fail-open). Rate limit
errors are `429 RATE_LIMITED` with `Retry-After`.

### Audit conventions

All auth rows use `store_id=00000000-0000-0000-0000-000000000000` (reserved global sentinel),
`biz_type=AUTH`, `source=AUTH_API`; store/member rows use the target `store_id`,
`source=STORE_API`; ops access denials use `source=OPS_API`, `biz_type=STORE_ACCESS`.
Actions include `AUTH_REGISTER`, `AUTH_LOGIN_SUCCESS`, `AUTH_LOGIN_FAILED`,
`AUTH_REFRESH_ROTATED`, `AUTH_REFRESH_DENIED`, `AUTH_LOGOUT`, `STORE_CREATED`, `STORE_UPDATED`,
`STORE_MEMBER_ADDED`, `STORE_MEMBER_UPDATED`, `STORE_MEMBER_REMOVED`,
`CROSS_STORE_ACCESS_DENIED`, `ACCESS_DENIED`. Payloads are masked and contain no passwords,
tokens, cookies or key material.

## T07 catalog reads

Implemented read-only catalog APIs per D19 (`specs/openapi/shopops-java.json`):

- Public mall: `GET /api/mall/stores` (paged, active DEMO/REAL only, excludes EVAL),
  `GET /api/mall/categories` (flat ACTIVE list ordered by `sort_no,id`),
  `GET /api/mall/products` (`store_id/category_id/keyword`, `page/page_size/sort` with
  `created_at`/`-created_at` only), `GET /api/mall/products/{id}`.
- Mall responses never include `cost_cents`, compliance/risk/version or other internal fields;
  mall SKU includes `available = max(0, on_hand - reserved - locked)`. Display price is the
  minimum price among ACTIVE, non-deleted SKUs (out-of-stock products still show price).
- `category_id` filters include descendant categories; keyword matches title/brand/description
  (ops additionally matches `spu_code`). Default order is `created_at DESC, id ASC`.
- Mall detail: missing/invalid UUID, EVAL store or inactive store -> `404 NOT_FOUND`; visible
  store product that is offline/deleted -> `404 PRODUCT_NOT_ONLINE`.
- Ops: `GET /api/ops/products` (status/category/keyword/page/sort, excludes deleted and
  `DELETED` filter returns empty), `GET /api/ops/products/{id}` (`OpsProductDetail` with
  cost-bearing SKUs, `compliance` from latest check or null, `current_approval: null`),
  `GET /api/ops/products/{id}/versions` (paged snapshots). Requires Bearer JWT + `X-Store-Id`
  and `OPS_READ` (STORE_ADMIN/OPS/CS/APPROVER); cross-store product IDs return
  `403 CROSS_STORE_ACCESS` with audit; platform admins/consumers are rejected.
- Static placeholders: classpath `static/seed/**` is served at `/seed/**` and permitted for GET;
  gateway Nginx proxies `/seed/` to backend-java so `/seed/placeholders/*.svg` is publicly
  readable without exposing other resources.

## T08 cart / address / checkout / orders

Implemented authenticated consumer APIs per D20 (`specs/openapi/shopops-java.json`):

- Addresses: `GET/POST /api/mall/addresses`, `PATCH/DELETE /api/mall/addresses/{id}`,
  `POST /api/mall/addresses/{id}/default`. Owner-only, soft delete, one default address per
  user (first address auto-default; deleting default does not auto-promote), CN mobile
  `^1[3-9]\d{9}$`, response returns full address to owner while logs/audit/trace mask phone
  and never store full detail. Pagination default 20/max 100.
- Cart: `GET /api/mall/cart?store_id=`, `POST /api/mall/cart/items`,
  `PATCH/DELETE /api/mall/cart/items/{itemId}`. One cart per `(user_id, store_id)`; same SKU
  merges; invalid SKU/product/stock items stay with `valid=false` + `invalid_reason`;
  `PATCH` invalid/insufficient -> `422 CART_ITEM_INVALID`; cross-store SKU -> `MIXED_STORE_CART`.
  Cart includes product title/spec/image/price/line amount/available/product status and totals
  (`total_item_cents` valid items, `selected_amount_cents` valid+selected, `item_count` valid qty).
- Checkout preview: `POST /api/mall/checkout/preview` validates address/items/store/config and
  returns backend-computed amounts (freight: `total_item_cents >= free_shipping_threshold_cents`
  ? 0 : freight_flat_cents; discount 0; coupon_id non-empty -> `409 COUPON_UNAVAILABLE`), no
  order/inventory mutation. Items shape follows `CheckoutPreviewItem`.
- Orders: `POST /api/mall/orders` requires `Idempotency-Key` (8-128 chars) and creates one
  store order atomically: order + item snapshots + conditional inventory reserve
  (`ORDER_RESERVE` logs) + Outbox `order.created` + audit + ordered cart items removal.
  `GET /api/mall/orders` (from/to/status/page/page_size/sort=created_at, default -created_at)
  returns summaries without items/payments/refunds; `GET /api/mall/orders/{id}` returns full
  items plus `payments: []` / `refunds: []` placeholders. `POST /api/mall/orders/{id}/cancel`
  requires `Idempotency-Key`; `PENDING_PAYMENT -> CANCELLED` releases reserve once via CAS
  (`ORDER_RELEASE` + Outbox `order.cancelled` + audit); repeated cancel returns 200 idempotent;
  PAID+ returns `409 ORDER_NOT_CANCELLABLE`. `PATCH /api/mall/orders/{id}/address` allowed in
  `PENDING_PAYMENT/PAID` only, snapshots new address + audit masked; otherwise
  `409 ADDRESS_NOT_CHANGEABLE`.
- Idempotency: `idempotency_records` states `IN_PROGRESS/COMPLETED/FAILED`; same key+same
  canonical request hash replays first Order response; different hash -> `IDEMPOTENCY_CONFLICT`;
  concurrent in-progress -> `REQUEST_IN_PROGRESS` (with Retry-After); FAILED records can be
  retried with same key+hash; TTL 24h. Cancel release idempotency is additionally guarded by
  order state CAS (`order_id + CANCELLED` semantics).
- Timeout scan: `OrderTimeoutService.scanExpiredOrders(now)` cancels expired `PENDING_PAYMENT`
  orders per order in its own transaction using `payment_timeout_minutes` from
  `store_configs(ORDER)`, falling back to bundled `seed/config-defaults.json` (REAL stores
  without config rows). Scheduler enabled via `shopops.order.timeout-scan-enabled` (disabled in
  test profile); tests call the explicit-now method.
- Inventory write path relies only on MySQL conditional updates
  (`on_hand - reserved - locked >= qty`, `reserved >= qty`) sorted by `sku_id`; no Redis business
  rejection. `inventory.changed` Outbox events remain T14 scope; T08 writes `inventory_logs` only.

## T11 approval / confirmation core

Implemented per D21 (`specs/openapi/shopops-java.json`, `specs/actions/action-registry.json`):

- Action Registry snapshot: classpath `contract/action-registry.json` (parity test); 29 actions +
  direct actions. `GET /api/ops/actions/catalog` returns typed `ActionCatalog` with
  `risk_level` (APPROVAL=HIGH, CONFIRMATION=MEDIUM), `params_schema`, `prehook_injected_fields`,
  `pending_object_state`, and `executor_available`. Production registers **no** ActionHandler, so
  `POST /api/ops/actions` for any action returns `501 NOT_IMPLEMENTED` without creating approvals or
  pending objects. Tests register mock handlers only in `src/test` (`@Profile("test")`).
- `POST /api/ops/actions`: required `Idempotency-Key`; action/mode/role checks including
  `APPROVAL_REQUIRED`/`CONFIRMATION_REQUIRED`; recursive system-field rejection; lightweight
  `params_schema` subset validation (raw params may omit injected fields); preHook injection/domain
  validation/`biz_id`; full effective params validation; RFC 8785 controlled JCS + SHA-256
  `params_hash`; deterministic unique `request_key`; `expires_at` from `store_configs(APPROVAL)`
  with `SeedCatalog` fallback; `CREATED` event + audit in one transaction.
- Queries: `GET /api/ops/approvals` (`status/mode/biz_type`, `page/page_size`, sort
  `created_at`/`-created_at`, default `-created_at`, id ASC tie-break) and
  `GET /api/ops/approvals/{id}` / `/events` (events fixed `created_at ASC, id ASC`). Active store
  members get read-only access; cross-store approval IDs return `403 CROSS_STORE_ACCESS` + audit;
  missing -> 404. Responses derive `requester_name`/`decided_by_name`/`actor_name` (`nickname`
  then `username`) and sanitize params/evidence/summary/comments.
- Decisions: `approve` (APPROVAL, STORE_ADMIN/APPROVER, never requester), `confirm`
  (CONFIRMATION, active member including requester), `reject`/`request-revision` (reason required
  trim 1..1024), `cancel` (requester only; PENDING or APPROVED before execution starts). All require
  `Idempotency-Key`; row lock + version CAS guard concurrent transitions; terminal/expired mapping
  returns `STATE_CONFLICT`/`APPROVAL_CONSUMED`/`APPROVAL_EXPIRED`/`SELF_APPROVAL_FORBIDDEN`.
  Lazy expiry transitions `EXPIRED` in an independently committed transaction before
  `APPROVAL_EXPIRED` is returned.
- Two-phase execution: decision transaction commits `APPROVED` + events/Outbox/audit/onDecision;
  synchronous fast-path dispatch outside the decision transaction (response is 200 with current
  status; `executed=true` only when `EXECUTED` and `consumed_at` non-null), plus scheduled due
  scan fallback. Phase 1 runs handler business effects + approval `EXECUTED` + `approval.executed`
  in one transaction; any failure rolls it back. Phase 2 runs in a `REQUIRES_NEW` transaction:
  retryable failures increment `execution_attempts` (<= `approval_execution_max_retries`) and write
  `EXECUTION_RETRY_SCHEDULED` + audit only (no Outbox per D7); terminal failure writes
  `EXECUTION_FAILED` + `approval.execution_failed` + pending writeback. Because there is no
  `next_retry_at` column, next attempt is derived from the latest retry event `created_at` +
  `approval_execution_backoff_seconds[min(attempt-1, len-1)]`; APPROVED without a retry event is
  due immediately. Expiry takes precedence over execution/retry; scanner writes `approval.expired`.
- `approval_events` is append-only with enum `CREATED/APPROVED/CONFIRMED/REJECTED/
  REVISION_REQUESTED/CANCELLED/EXPIRED/EXECUTED/EXECUTION_RETRY_SCHEDULED/EXECUTION_FAILED`.
  `processed_events(consumer_name='approval-executor')` makes repeated decision-event delivery
  idempotent. Responses/audit/Outbox error messages mask secrets/phones/emails/addresses and never
  expose stack traces; raw params stay in DB only for hash/execution.
- Scheduler flags: `shopops.approval.execution-scan-enabled/interval-ms/batch-size` and
  `expiry-scan-enabled/interval-ms/batch-size` (both disabled in test profile; tests call explicit
  `now` methods and mock handlers using existing `anomaly_tickets`/`anomaly_actions` rows). No DDL
  migration was added (53 business tables unchanged).

## T09 payment adapter / callbacks

Implemented per D22 (`specs/openapi/shopops-java.json`), v1 Mock Payment Adapter:

- `POST /api/mall/orders/{id}/pay`: Bearer JWT owner-only; required `Idempotency-Key`; body
  `{channel?}` (omitted/default/only `MOCK`, others 400). Order must be `PENDING_PAYMENT` and
  `now < payment_deadline_at`. First pay creates the single `payments` row (`attempt_no=1`,
  `amount_cents=orders.payable_cents`); new key while `PENDING` returns current payment without
  incrementing; `FAILED/TIMEOUT` before deadline increments `attempt_no`, resets `PENDING`, clears
  `callback_id/paid_at` and generates a new mock provider no; `SUCCEEDED/CANCELLED` -> 409
  `PAYMENT_NOT_ALLOWED`; order non-pending -> 409 `ORDER_NOT_PAYABLE`; expired -> 409
  `PAYMENT_TIMEOUT`. Payment response includes `mock_payment` only when the mock adapter is active,
  the trigger property is true and environment is dev/test/demo; `Order.latest_payment` summary is
  returned in both list and detail, full `payments` only in detail.
- `POST /api/callbacks/payments/{provider}`: no user JWT (`SecurityConfig` permits only POST
  `/api/callbacks/payments/**`); v1 provider `mock`. D5 HMAC-SHA256 is verified over the exact raw
  body bytes with signature input `{timestamp}.{callback_id}.{raw_body}` (hex case-insensitive);
  `X-Callback-Timestamp` accepts epoch seconds or ISO-8601 and is checked against
  `payment_callback_window_minutes` from `store_configs(ORDER)` (SeedCatalog fallback);
  malformed/missing headers or invalid signature/window -> 401 `WEBHOOK_SIGNATURE_INVALID`;
  malformed envelope/unknown provider/unknown order/unknown event type -> 400 `VALIDATION_ERROR`.
  Supported event types are `payment.succeeded` and `payment.failed`; payload requires
  `order_id/attempt_no/amount_cents` and optional `payment_id/external_payment_no/failure_reason`.
  `X-Callback-Id` is the authoritative idempotency key; body `event_id` is required but not required
  to equal it. Deterministic UUID + `processed_events(consumer_name='payment-callback:<paymentId>')`
  and `payments.callback_id` UNIQUE make duplicates idempotent (`200 ack DUPLICATE`) and detect
  callback-id reuse across payments (`PAYMENT_EXCEPTION` anomaly, no state change). No DDL changes.
- Success callback transaction locks order then payment, verifies current attempt/amount/order/
  deadline/optional payment_id/external no, sets payment `SUCCEEDED` + `paid_at` and order `PAID`,
  confirms inventory (`on_hand-=qty, reserved-=qty`, `ORDER_CONFIRM_SALE`), writes Outbox `order.paid`
  (`paid_at` ISO-8601 UTC) and `payment.callback.processed{status:SUCCEEDED}`, and audit
  `PAYMENT_SUCCEEDED/ORDER_PAID`. Failure callback only transitions current `PENDING` payment to
  `FAILED`, keeps order `PENDING_PAYMENT` retryable, and writes `payment.callback.processed{status:FAILED}`.
  Business mismatches (amount/attempt/payment_id/external no, stale/duplicate success, cancelled
  order, success after deadline, cross-payment callback id, failure after success) return 200
  `PaymentCallbackAck{outcome:PAYMENT_EXCEPTION}` and upsert `anomaly_tickets(PAYMENT_EXCEPTION,
  HIGH, P1, active_key=PAYMENT_EXCEPTION:ORDER:<orderId>)` + audit, without changing order/payment/
  inventory; `PAYMENT_EXCEPTION` is an anomaly type, not an HTTP error code. Signature/secret/raw
  body are never logged or returned; audit/evidence/external payment numbers are masked.
- T08 cancel/timeout transactions update `PENDING` payments to `CANCELLED` (user cancel) / `TIMEOUT`
  (timeout scanner) via `PaymentLifecycleService` under the same order->payment lock order; existing
  `ORDER_RELEASE` is written once; paid orders cannot be cancelled (`ORDER_NOT_CANCELLABLE`); late
  callbacks never revive terminal orders. Cancel/timeout emit no synthetic
  `payment.callback.processed`.
- `POST /api/mall/orders/{id}/pay/mock-callback` (dev/test only): Bearer JWT owner-only, required
  `Idempotency-Key`, body `{outcome:"SUCCESS"|"FAILED"}`; returns `MockPaymentCallbackResponse`.
  Enabled only when `shopops.payment.mock-trigger-enabled=true` and
  `shopops.auth.environment` is dev/test/demo; otherwise 404 `NOT_FOUND`. Internally builds a D5
  signed callback and runs the real callback processor (signature/window/idempotency/state machine/
  inventory/Outbox/audit); secret/signature/raw body never leave the service.
- Mock secret: `shopops.payment.mock.secret` (`PAYMENT_MOCK_CALLBACK_SECRET`), test profile uses an
  independent test secret; production deployments must override the placeholder. Adapter selection:
  `shopops.payment.adapter` (default `mock`). Stuck PENDING scan:
  `shopops.payment.stuck-scan-enabled/interval-ms` (disabled in test), threshold
  `payment_pending_stuck_hours` from ORDER config / SeedCatalog, writes/updates
  `anomaly_tickets(PAYMENT_EXCEPTION)` + audit only (no `anomaly.detected` Outbox in T09).

## T10 logistics / receipt / reviews

Implemented per D23 (`specs/openapi/shopops-java.json`), v1 Mock Logistics Adapter, no DDL changes:

- `POST /api/ops/orders/{id}/ship`: Bearer JWT + `X-Store-Id` + required `Idempotency-Key`;
  `STORE_ADMIN`/`OPS`; body `{carrier?}` default `MOCK`, trimmed ≤64; only `PAID` orders with no
  active refund (`PENDING_APPROVAL`/`APPROVED`/`REFUNDING` -> 409 `REFUND_IN_PROGRESS` plus
  independent `ORDER_SHIP_REFUSED` audit); one `ORIGINAL` shipment per order; transaction locks
  order then creates logistics (`tracking_no=MOCKTRACK-<orderId>`, status `CREATED`) + initial
  `CREATED` event (internal `external_event_id` never exposed) + `notifications(USER,ORDER_SHIPPED,
  CREATED)` without address/phone + Outbox `order.shipped`/`logistics.updated` + audit
  `ORDER_SHIPPED`/`LOGISTICS_CREATED`. Same key replays first `Logistics`; different key on
  non-PAID -> 409 `STATE_CONFLICT`.
- `POST /api/callbacks/logistics/{provider}`: no user JWT (`SecurityConfig` permits only POST
  `/api/callbacks/logistics/**`); v1 provider `mock`; D5 HMAC-SHA256 over `{timestamp}.{callback_id}.{raw_body}`
  exact raw bytes, timestamp epoch seconds or ISO-8601, window reuses `payment_callback_window_minutes`;
  bad/missing headers/signature/window -> 401 `WEBHOOK_SIGNATURE_INVALID`; unknown
  provider/tracking/event/structure or cross-logistics callback id -> 400 `VALIDATION_ERROR`.
  Event types `logistics.picked_up/in_transit/out_for_delivery/delivered/exception`; payload
  `tracking_no` + `event_time` (+ optional ≤512 description sanitized for phone/email). Callback id
  idempotency uses `logistics_events.external_event_id`; duplicate same logistics -> 200
  `DUPLICATE`; older `event_time` is recorded/audited `LOGISTICS_EVENT_OUT_OF_ORDER` as
  `OUT_OF_ORDER` without status/order change; forward skipping allowed; `STALLED` recovers on
  `IN_TRANSIT`/`OUT_FOR_DELIVERY`/`DELIVERED`; `EXCEPTION` recovers on `IN_TRANSIT`/`DELIVERED`
  with `LOGISTICS_EXCEPTION_RECOVERED` audit and adds only audit (no anomaly type); `DELIVERED`
  is terminal with later events recorded as `IGNORED`. Delivery drives order `SHIPPED->DELIVERED`
  with `delivered_at=event_time` (`order.delivered` Outbox + audit), leaving already
  delivered/completed orders unchanged; each status change writes `logistics.updated` Outbox.
- `GET /api/mall/orders/{id}/logistics` owner-only (others/unshipped 404), `GET
  /api/ops/orders/{id}/logistics` active store member read (cross-store 403 + audit, missing 404),
  and `GET /api/ops/orders` / `GET /api/ops/orders/{id}` store-scoped order list/detail (from/to/
  status/risk_level/page/page_size/sort whitelist `created_at`; summary has `latest_payment` and
  `has_active_refund` without items/payments/refunds/reviews; detail includes items/payments/
  refunds/reviews/address). `LogisticsQueryService` exposes reusable read methods for T14/T24.
- `POST /api/mall/orders/{id}/confirm-receipt`: owner-only + `Idempotency-Key`; `SHIPPED` and
  `DELIVERED` accepted: `SHIPPED` sets `delivered_at=now`/`order.delivered` then `COMPLETED`/
  `order.completed` in one transaction; `DELIVERED` -> `COMPLETED`; already `COMPLETED` with a new
  key returns 200 current order; other states 409 `STATE_CONFLICT`; logistics rows untouched.
- `POST /api/mall/orders/{id}/reviews`: owner-only + `Idempotency-Key`; only `COMPLETED` orders;
  `order_item_id` must belong to the order; rating 1..5, optional content ≤2000, optional images
  ≤9 × ≤1024; one review per order item (`product_reviews.status=PUBLISHED`); same key replays
  first 201 `Review`, different key on same item -> 409 `STATE_CONFLICT`; audit `REVIEW_CREATED`
  omits full content; `Order.reviews` returned only in detail.
- Auto-complete scanner: `DELIVERED` orders with `delivered_at + order_auto_complete_days <= now`
  (ORDER config fallback SeedCatalog; 0 allowed) move to `COMPLETED` via per-order CAS with
  `order.completed` Outbox + audit. Stall scanner: shipped ORIGINAL logistics not
  DELIVERED/EXCEPTION/STALLED whose latest effective event age exceeds `logistics_stall_hours`
  (ANOMALY config fallback SeedCatalog) transition to `STALLED`, write `logistics.updated` Outbox
  + `LOGISTICS_STALLED` audit, and upsert `anomaly_tickets(LOGISTICS_STALLED, scope ORDER,
  active_key=LOGISTICS_STALLED:ORDER:<orderId>)` with duration-based `HIGH/P1`/`MEDIUM/P2`/`LOW/P3`;
  no `anomaly.detected` Outbox and no auto-close. Scanner flags:
  `shopops.logistics.auto-complete-scan-enabled/interval-ms/batch-size` and
  `stall-scan-enabled/interval-ms/batch-size` (disabled in test profile; tests call explicit
  `now` methods).
- Dev/test-only `POST /api/ops/orders/{id}/logistics/mock-event`: Bearer + `X-Store-Id` +
  `Idempotency-Key`; `STORE_ADMIN`/`OPS`; body `{event_code,description?}`; enabled only for the
  mock adapter + `shopops.logistics.mock-trigger-enabled=true` + environment dev/test/demo,
  otherwise 404 `NOT_FOUND`; internally signs a D5 callback and invokes the real callback processor
  synchronously, returning `MockLogisticsEventResponse` without secret/signature/raw body.
  `Logistics.mock_logistics` uses the same gate. Mock secret:
  `shopops.logistics.mock.secret` (`LOGISTICS_MOCK_CALLBACK_SECRET`), dev placeholder default and
  independent test secret; never logged/returned; blank secret fails closed on verification.

## T12 refunds / returns / inspection / compensation

Implemented per D24 (`specs/openapi/shopops-java.json`), no DDL changes:

- Consumer APIs: `POST /api/mall/orders/{id}/refund-requests` (owner + `Idempotency-Key`; REFUND_ONLY
  PAID unshipped all items full payable; RETURN_REFUND SHIPPED/DELIVERED/COMPLETED within
  `return_window_days`; whole-item `paid_amount_cents`; freight cumulative cap for eligible reason
  codes; creates refunds PENDING_APPROVAL + refund_items + CREATE_REFUND approval + `refund.requested`);
  `GET /api/mall/refunds/{refundId}`; `POST /api/mall/refunds/{refundId}/cancel` (PENDING_APPROVAL
  cancels linked approval, AWAITING_RETURN pre-shipment cancels return order);
  `POST /api/mall/refunds/{refundId}/return-shipment` (AWAITING_RETURN + return_order CREATED ->
  IN_TRANSIT).
- Approval integration: `CreateRefundActionHandler` / `CreateCompensationActionHandler` are
  production `ActionHandler`s (catalog `executor_available=true`) for `/api/ops/actions`
  CREATE_REFUND/CREATE_COMPENSATION; preHook computes amounts/creates pending refunds; approve ->
  APPROVED + `refund.approved`, reject -> REJECTED, revision/expire/cancel/execution failure ->
  CANCELLED; phase-1 execution moves REFUND_ONLY/COMPENSATION -> REFUNDING with Mock
  `MOCKREFUND-<refundId>` payment_refund_no, RETURN_REFUND -> AWAITING_RETURN + return_orders
  CREATED; compensation never changes inventory/order fulfillment.
- Ops APIs: `GET /api/ops/refunds` (active store member read; from/to/status/refund_type/page/
  page_size/sort created_at), `GET /api/ops/refunds/{id}`, `POST /api/ops/refunds/{id}/return-received`
  (STORE_ADMIN/OPS/CS -> received_at + refund/return INSPECTING), `POST /api/ops/refunds/{id}/inspection`
  (STORE_ADMIN/OPS; PASS -> return PASSED + refund REFUNDING + one-time `REFUND_RESTOCK` inventory
  log/audit + payment refund initiation; FAIL -> return/refund FAILED without restock/refund;
  no overwrite), `POST /api/ops/refunds/{id}/manual-close` (STORE_ADMIN/OPS/APPROVER; REFUNDING ->
  FAILED with reason, FAILED idempotent, no amount/order/inventory changes).
- Refund callbacks reuse `POST /api/callbacks/payments/{provider}` D5 HMAC/window with
  `event_type=refund.succeeded/refund.failed`, payload `refund_id/order_id/amount_cents/
  payment_refund_no` (+ optional `external_refund_no/failure_reason/completed_at`);
  `PaymentCallbackAck` adds `REFUND_EXCEPTION`, `refund_id`, `refund_status`. `refund.succeeded`
  only REFUNDING -> SUCCEEDED, accumulates `orders.refunded_cents`, `refund.succeeded` Outbox +
  audit; REFUND_ONLY full success also restocks all items once, cancels PAID order, writes
  `order.cancelled` + audit; RETURN_REFUND/COMPENSATION do not restock again; Payment stays
  SUCCEEDED. `refund.failed` only REFUNDING -> FAILED with failure_reason/Outbox/audit; duplicate
  callback 200 DUPLICATE; business anomalies 200 REFUND_EXCEPTION + audit without state change;
  cross payment/refund callback_id reuse 400.
- `Order` responses expose `refund_eligible` / `refundable_cents` (list + detail) and
  `refund_window_ends_at` / `refundable_items` (detail); six write APIs use `Idempotency-Key` with
  replay/conflict/concurrent `REQUEST_IN_PROGRESS`; lock order order -> refund -> return_order
  (approval chain locks approval row first).

## Run tests

Requires Docker (Testcontainers MySQL 8 and Redis 7). From `backend-java/`:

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

