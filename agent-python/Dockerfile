# T03 Python Agent Harness image (FastAPI + Alembic).
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PYTHONPATH=/app \
    SHOPOPS_ENV=dev

WORKDIR /app

COPY pyproject.toml README.md ./
COPY app ./app
COPY alembic.ini ./
COPY migrations ./migrations
COPY scripts/entrypoint.sh ./scripts/entrypoint.sh

# Override with --build-arg PIP_INDEX_URL=... when using another registry/mirror.
ARG PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple

RUN pip install --no-cache-dir --index-url "${PIP_INDEX_URL}" . \
    && chmod +x ./scripts/entrypoint.sh \
    && useradd --create-home --uid 10001 shopops

USER shopops
EXPOSE 8000

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=8 \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2)" || exit 1

ENTRYPOINT ["./scripts/entrypoint.sh"]
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log", "--proxy-headers"]
