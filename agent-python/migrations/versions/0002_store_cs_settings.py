"""Add store_cs_settings table for consumer AI customer service (D33).

Revision ID: 0002_store_cs_settings
Revises: 0001_initial_agent_schema
Create Date: 2026-12-30
"""
from __future__ import annotations

from alembic import op

revision = "0002_store_cs_settings"
down_revision = "0001_initial_agent_schema"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        """CREATE TABLE IF NOT EXISTS `store_cs_settings` (
  `store_id` CHAR(36) NOT NULL,
  `ai_enabled` TINYINT(1) NOT NULL DEFAULT 1,
  `welcome_message` VARCHAR(500) NOT NULL,
  `quick_questions_json` JSON NULL,
  `tone` VARCHAR(32) NOT NULL DEFAULT 'FRIENDLY',
  `handoff_message` VARCHAR(500) NOT NULL,
  `updated_by` CHAR(36) NULL,
  `created_at` DATETIME NOT NULL,
  `updated_at` DATETIME NOT NULL,
  PRIMARY KEY (`store_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci"""
    )


def downgrade() -> None:
    op.execute("DROP TABLE IF EXISTS `store_cs_settings`")
