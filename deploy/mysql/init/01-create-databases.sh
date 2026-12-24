#!/bin/bash
# ShopOps MySQL 8 bootstrap:
# - two logical databases: shopops (Java-owned) and shopops_agent (Python-owned)
# - two least-privilege accounts: Java account can only access shopops; Python only shopops_agent.
# Passwords/usernames come from environment variables (see .env.example); no secrets live here.
set -euo pipefail

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required}"
: "${SHOPOPS_JAVA_DB_USER:?SHOPOPS_JAVA_DB_USER is required}"
: "${SHOPOPS_JAVA_DB_PASSWORD:?SHOPOPS_JAVA_DB_PASSWORD is required}"
: "${SHOPOPS_PYTHON_DB_USER:?SHOPOPS_PYTHON_DB_USER is required}"
: "${SHOPOPS_PYTHON_DB_PASSWORD:?SHOPOPS_PYTHON_DB_PASSWORD is required}"

sql_escape() {
  printf '%s' "$1" | sed "s/\\\\/\\\\\\\\/g; s/'/''/g"
}

JAVA_USER="$(sql_escape "${SHOPOPS_JAVA_DB_USER}")"
JAVA_PASS="$(sql_escape "${SHOPOPS_JAVA_DB_PASSWORD}")"
PY_USER="$(sql_escape "${SHOPOPS_PYTHON_DB_USER}")"
PY_PASS="$(sql_escape "${SHOPOPS_PYTHON_DB_PASSWORD}")"

mysql --protocol=socket -uroot -p"${MYSQL_ROOT_PASSWORD}" <<SQL
CREATE DATABASE IF NOT EXISTS \`shopops\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS \`shopops_agent\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS '${JAVA_USER}'@'%' IDENTIFIED BY '${JAVA_PASS}';
ALTER USER '${JAVA_USER}'@'%' IDENTIFIED BY '${JAVA_PASS}';
GRANT ALL PRIVILEGES ON \`shopops\`.* TO '${JAVA_USER}'@'%';

CREATE USER IF NOT EXISTS '${PY_USER}'@'%' IDENTIFIED BY '${PY_PASS}';
ALTER USER '${PY_USER}'@'%' IDENTIFIED BY '${PY_PASS}';
GRANT ALL PRIVILEGES ON \`shopops_agent\`.* TO '${PY_USER}'@'%';

FLUSH PRIVILEGES;
SQL

echo "ShopOps MySQL init complete: databases shopops/shopops_agent and isolated accounts created."
