# agent-python (T01 placeholder)

Minimal FastAPI placeholder exposing:

- `GET /health` → `200 {"status":"ok",...}` (Python service health check)
- `GET /api/agent/health` → `200` (placeholder route for Nginx `/api/agent/**` smoke check)

T03 replaces this directory with the formal FastAPI + Alembic + Fake Model Provider skeleton.
No Agent runtime, tools, RAG or evaluation code exists here in T01.
