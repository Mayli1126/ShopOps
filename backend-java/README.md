# backend-java (T01 placeholder)

Minimal Java 21 HTTP placeholder exposing:

- `GET /actuator/health` → `200 {"status":"UP",...}`
- `GET /api/ops/health` → `200 {"status":"UP",...}` (public Java health API from §8.4.9)

T02 replaces this directory with the Spring Boot modular monolith skeleton, Flyway/MyBatis-Plus,
OpenAPI wiring and real health check. No business code exists here in T01.
