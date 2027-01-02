from __future__ import annotations

import os
import re
import subprocess
import sys
from pathlib import Path

import pytest
from sqlalchemy import create_engine, inspect, text

pytestmark = pytest.mark.integration

AGENT_ROOT = Path(__file__).resolve().parents[1]
REPO_ROOT = Path(__file__).resolve().parents[2]
SPEC_SQL = REPO_ROOT / "specs" / "db" / "shopops_agent.draft.sql"
EXPECTED_REVISION = "0002_store_cs_settings"


def _expected_schema() -> tuple[list[str], dict[str, list[str]], dict[str, set[str]]]:
    sql = SPEC_SQL.read_text(encoding="utf-8")
    tables = re.findall(r"CREATE TABLE `([^`]+)`", sql)
    columns: dict[str, list[str]] = {}
    indexes: dict[str, set[str]] = {}
    for match in re.finditer(r"CREATE TABLE `([^`]+)` \((.*?)\) ENGINE=", sql, re.S):
        table = match.group(1)
        body = match.group(2)
        table_columns: list[str] = []
        table_indexes: set[str] = set()
        for raw_line in body.splitlines():
            line = raw_line.strip().rstrip(",")
            column_match = re.match(r"`([^`]+)`", line)
            if column_match:
                table_columns.append(column_match.group(1))
                continue
            index_match = re.match(r"(?:UNIQUE KEY|KEY)\s+`([^`]+)`", line)
            if index_match:
                table_indexes.add(index_match.group(1))
        columns[table] = table_columns
        indexes[table] = table_indexes
    return tables, columns, indexes


def _run_alembic(url: str, *args: str) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env["SHOPOPS_AGENT_DB_URL"] = url
    result = subprocess.run(
        [sys.executable, "-m", "alembic", *args],
        cwd=AGENT_ROOT,
        env=env,
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, f"alembic {' '.join(args)} failed\nSTDOUT:\n{result.stdout}\nSTDERR:\n{result.stderr}"
    return result


@pytest.fixture(scope="module")
def empty_mysql_url() -> str:
    override = os.environ.get("SHOPOPS_TEST_MYSQL_URL")
    if override:
        yield override
        return

    from testcontainers.mysql import MySqlContainer

    with MySqlContainer(
        "mysql:8.0",
        username="test",
        password="test",
        dbname="shopops_agent",
        root_password="test",
    ) as mysql:
        url = mysql.get_connection_url()
        separator = "&" if "?" in url else "?"
        if "charset=" not in url:
            url = f"{url}{separator}charset=utf8mb4"
        yield url


def test_empty_database_upgrade_head_creates_15_tables_and_alembic_version(empty_mysql_url: str) -> None:
    expected_tables, expected_columns, expected_indexes = _expected_schema()
    assert len(expected_tables) == 15

    engine = create_engine(empty_mysql_url, future=True)
    try:
        with engine.connect() as connection:
            initial_tables = set(inspect(connection).get_table_names())
        assert initial_tables == set(), f"migration test requires an empty database, found: {sorted(initial_tables)}"

        _run_alembic(empty_mysql_url, "upgrade", "head")
        # Running upgrade again must be a no-op.
        _run_alembic(empty_mysql_url, "upgrade", "head")

        with engine.connect() as connection:
            inspector = inspect(connection)
            actual_tables = set(inspector.get_table_names())
            assert actual_tables == set(expected_tables) | {"alembic_version", "store_cs_settings"}
            assert len(actual_tables) == 17

            for table in expected_tables:
                actual_columns = {column["name"] for column in inspector.get_columns(table)}
                assert actual_columns == set(expected_columns[table]), f"column mismatch for {table}"

                actual_indexes = {index["name"] for index in inspector.get_indexes(table)}
                actual_indexes.update(
                    constraint["name"] for constraint in inspector.get_unique_constraints(table)
                )
                missing_indexes = expected_indexes[table] - actual_indexes
                assert not missing_indexes, f"missing indexes for {table}: {sorted(missing_indexes)}"

            version = connection.execute(text("SELECT version_num FROM alembic_version")).scalar_one()
            assert version == EXPECTED_REVISION
            print(f"VERIFIED_TABLES ({len(actual_tables)}): {sorted(actual_tables)}")
            print(f"VERIFIED_ALEMBIC_VERSION: {version}")

        _run_alembic(empty_mysql_url, "downgrade", "base")
        with engine.connect() as connection:
            remaining_tables = set(inspect(connection).get_table_names())
            assert remaining_tables <= {"alembic_version"}
            assert set(expected_tables).isdisjoint(remaining_tables)
    finally:
        engine.dispose()
