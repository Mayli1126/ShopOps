#!/usr/bin/env sh
# Run python-owned migrations before serving; migration failures abort startup.
set -eu
python -m alembic upgrade head
exec "$@"
