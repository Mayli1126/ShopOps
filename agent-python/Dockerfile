# T03 Python Agent Harness image (FastAPI + Alembic).
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PYTHONPATH=/app \
    SHOPOPS_ENV=dev

WORKDIR /app

COPY pyproject.toml README.md ./

# Override with --build-arg PIP_INDEX_URL=... when using another registry/mirror.
ARG PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple
# Prefer the CPU-only PyTorch wheel; avoids gigabytes of CUDA runtime libraries in slim images.
ARG TORCH_INDEX_URL=https://download.pytorch.org/whl/cpu
# Optional local Embedding/Reranker dependencies (sentence-transformers + torch).
# Default false keeps normal images small and CI fast; build with
# `--build-arg INSTALL_MODELS=true` for EMBEDDING_BACKEND=local / RERANKER_BACKEND=local.
ARG INSTALL_MODELS=false

# Local model containers load weights exclusively from the mounted HuggingFace cache.
ENV HF_HUB_OFFLINE=1 \
    TRANSFORMERS_OFFLINE=1 \
    HF_HUB_DISABLE_TELEMETRY=1 \
    TOKENIZERS_PARALLELISM=false

# Install Python dependencies in a cached layer before copying app source.
RUN mkdir -p app && touch app/__init__.py \
    && if [ "${INSTALL_MODELS}" = "true" ]; then \
      pip install --no-cache-dir --retries 5 --timeout 120 --index-url "${TORCH_INDEX_URL}" --extra-index-url "${PIP_INDEX_URL}" torch \
      && pip install --no-cache-dir --retries 5 --timeout 120 --index-url "${PIP_INDEX_URL}" ".[models]" \
      && python -c "import sentence_transformers"; \
    else \
      pip install --no-cache-dir --retries 5 --timeout 120 --index-url "${PIP_INDEX_URL}" .; \
    fi \
    && rm -rf app \
    && useradd --create-home --uid 10001 shopops

COPY app ./app
COPY alembic.ini ./
COPY migrations ./migrations
COPY scripts/entrypoint.sh ./scripts/entrypoint.sh
COPY scripts/seed_knowledge.py ./scripts/seed_knowledge.py

RUN pip install --no-cache-dir --no-deps --no-build-isolation . \
    && chmod +x ./scripts/entrypoint.sh

USER shopops
EXPOSE 8000

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=8 \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2)" || exit 1

ENTRYPOINT ["./scripts/entrypoint.sh"]
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log", "--proxy-headers"]
