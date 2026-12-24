-- ShopOps Agent Database DDL Draft (v2.1)
-- Scope: ONLY the 15 Agent/knowledge/evaluation tables defined by IMP §3.3.
-- Engine: MySQL 8 / InnoDB / utf8mb4. All timestamps are UTC DATETIME(3).
-- No INSERT statements, no Alembic version binding, no business (shopops) tables.
-- Sensitive data rules:
--   * agent_run_credentials.token_ciphertext stores encrypted delegation token only (never plaintext/logs).
--   * agent_checkpoints.state_json may be encrypted at application layer.
--   * agent_tool_calls.args_json_redacted / result_json_redacted are redacted before storage.
--   * Never store full JWT, password, payment secrets, or unredacted PII in this database.

SET NAMES utf8mb4;

-- 1. Agent runs
CREATE TABLE `agent_runs` (
  `id` CHAR(36) NOT NULL,
  `trace_id` CHAR(36) NOT NULL,
  `user_id` CHAR(36) NOT NULL,
  `store_id` CHAR(36) NOT NULL,
  `conversation_id` CHAR(36) NULL,
  `goal` TEXT NOT NULL,
  `status` VARCHAR(32) NOT NULL COMMENT 'PENDING/RUNNING/WAITING_APPROVAL/WAITING_CONFIRMATION/WAITING_EVENT/VERIFYING/RESUMING/SUCCEEDED/FAILED/MANUAL/CANCELLED',
  `current_node` VARCHAR(128) NULL,
  `progress` INT NOT NULL DEFAULT 0 COMMENT '0-100 (D14)',
  `parent_run_id` CHAR(36) NULL,
  `agent_name` VARCHAR(64) NULL,
  `execution_mode` VARCHAR(16) NOT NULL DEFAULT 'SINGLE' COMMENT 'SINGLE/MULTI',
  `model` VARCHAR(128) NULL,
  `prompt_version` VARCHAR(64) NULL,
  `harness_version` VARCHAR(64) NULL,
  `terminal_reason` VARCHAR(64) NULL COMMENT 'TASK_COMPLETED/APPROVAL_REJECTED/APPROVAL_EXPIRED/APPROVAL_REVISION_REQUESTED/MANUAL_TAKEOVER/USER_CANCELLED/TIMEOUT/DELEGATION_EXPIRED/MODEL_FAILED/TOOL_FAILED/VERIFY_FAILED/REPLAN_EXHAUSTED/BUDGET_EXCEEDED/LOOP_DETECTED',
  `error_code` VARCHAR(64) NULL,
  `error_message` TEXT NULL,
  `token_input` INT NOT NULL DEFAULT 0,
  `token_output` INT NOT NULL DEFAULT 0,
  `cost_microcents` BIGINT NOT NULL DEFAULT 0,
  `started_at` DATETIME(3) NULL,
  `finished_at` DATETIME(3) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_agent_runs_store_status` (`store_id`, `status`),
  KEY `idx_agent_runs_user_created` (`user_id`, `created_at`),
  KEY `idx_agent_runs_conversation_created` (`conversation_id`, `created_at`),
  KEY `idx_agent_runs_trace` (`trace_id`),
  KEY `idx_agent_runs_parent` (`parent_run_id`),
  CONSTRAINT `ck_agent_runs_progress` CHECK (`progress` BETWEEN 0 AND 100)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 2. Run-level delegation credentials (encrypted)
CREATE TABLE `agent_run_credentials` (
  `id` CHAR(36) NOT NULL,
  `run_id` CHAR(36) NOT NULL,
  `token_ciphertext` VARBINARY(4096) NOT NULL COMMENT 'encrypted with AGENT_TOKEN_ENCRYPTION_KEY; never log',
  `token_expires_at` DATETIME(3) NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_agent_run_credentials_run_id` (`run_id`),
  KEY `idx_agent_run_credentials_expires` (`token_expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 3. Model calls (no full prompt content)
CREATE TABLE `agent_model_calls` (
  `id` CHAR(36) NOT NULL,
  `run_id` CHAR(36) NOT NULL,
  `step_no` INT NOT NULL,
  `agent_name` VARCHAR(64) NULL,
  `provider` VARCHAR(64) NOT NULL,
  `model` VARCHAR(128) NOT NULL,
  `purpose` VARCHAR(64) NULL,
  `prompt_version` VARCHAR(64) NULL,
  `request_id` VARCHAR(128) NULL,
  `input_tokens` INT NOT NULL DEFAULT 0,
  `output_tokens` INT NOT NULL DEFAULT 0,
  `cost_microcents` BIGINT NOT NULL DEFAULT 0,
  `latency_ms` INT NOT NULL DEFAULT 0,
  `status` VARCHAR(32) NOT NULL,
  `error_code` VARCHAR(64) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_agent_model_calls_run_step` (`run_id`, `step_no`),
  KEY `idx_agent_model_calls_run_created` (`run_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 4. Tool calls (redacted args/results; approval_id internal link only)
CREATE TABLE `agent_tool_calls` (
  `id` CHAR(36) NOT NULL,
  `run_id` CHAR(36) NOT NULL,
  `step_no` INT NOT NULL,
  `agent_name` VARCHAR(64) NULL,
  `tool_name` VARCHAR(128) NOT NULL,
  `call_id` VARCHAR(128) NOT NULL,
  `idempotency_key` VARCHAR(128) NOT NULL,
  `args_hash` CHAR(64) NOT NULL,
  `args_json_redacted` JSON NULL,
  `result_json_redacted` JSON NULL,
  `status` VARCHAR(32) NOT NULL,
  `error_code` VARCHAR(64) NULL,
  `approval_id` CHAR(36) NULL,
  `duration_ms` INT NULL,
  `finished_at` DATETIME(3) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_agent_tool_calls_run` (`run_id`),
  KEY `idx_agent_tool_calls_run_call` (`run_id`, `call_id`),
  KEY `idx_agent_tool_calls_approval` (`approval_id`),
  KEY `idx_agent_tool_calls_idem` (`idempotency_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 5. Checkpoints (latest state; may encrypt state_json)
CREATE TABLE `agent_checkpoints` (
  `id` CHAR(36) NOT NULL,
  `run_id` CHAR(36) NOT NULL,
  `version` BIGINT NOT NULL,
  `node` VARCHAR(128) NOT NULL,
  `state_json` JSON NOT NULL COMMENT 'may be encrypted at application layer; no full tokens/passwords/unredacted PII',
  `approval_id` CHAR(36) NULL,
  `wait_id` CHAR(36) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_agent_checkpoints_run_version` (`run_id`, `version`),
  KEY `idx_agent_checkpoints_approval` (`approval_id`),
  KEY `idx_agent_checkpoints_wait` (`wait_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 6. Run waits
CREATE TABLE `agent_run_waits` (
  `id` CHAR(36) NOT NULL,
  `run_id` CHAR(36) NOT NULL,
  `wait_type` VARCHAR(32) NOT NULL,
  `event_type` VARCHAR(64) NOT NULL,
  `correlation_key` VARCHAR(128) NOT NULL,
  `status` VARCHAR(16) NOT NULL COMMENT 'WAITING/RESOLVED/EXPIRED/CANCELLED',
  `expires_at` DATETIME(3) NULL,
  `resolved_at` DATETIME(3) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_agent_run_waits_run_status` (`run_id`, `status`),
  KEY `idx_agent_run_waits_correlation` (`event_type`, `correlation_key`, `status`),
  KEY `idx_agent_run_waits_expires` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 7. Run events (SSE replay source)
CREATE TABLE `agent_run_events` (
  `id` CHAR(36) NOT NULL,
  `run_id` CHAR(36) NOT NULL,
  `seq` BIGINT NOT NULL,
  `event_type` VARCHAR(64) NOT NULL,
  `payload_json` JSON NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_agent_run_events_run_seq` (`run_id`, `seq`),
  KEY `idx_agent_run_events_run_created` (`run_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 8. Long-term/session memories (soft delete)
CREATE TABLE `agent_memories` (
  `id` CHAR(36) NOT NULL,
  `store_id` CHAR(36) NOT NULL,
  `memory_type` VARCHAR(32) NOT NULL COMMENT 'STORE_PREFERENCE/BAD_CASE_NOTE/SESSION_NOTE',
  `content` TEXT NOT NULL,
  `source_type` VARCHAR(32) NOT NULL,
  `source_id` VARCHAR(128) NOT NULL,
  `confidence` DECIMAL(5,4) NOT NULL COMMENT '0..1',
  `status` VARCHAR(16) NOT NULL COMMENT 'PROPOSED/ACTIVE/ARCHIVED',
  `expires_at` DATETIME(3) NULL,
  `created_by` CHAR(36) NOT NULL,
  `updated_by` CHAR(36) NULL COMMENT 'D12',
  `version` BIGINT NOT NULL DEFAULT 0 COMMENT 'D12 optimistic lock',
  `deleted_at` DATETIME(3) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_agent_memories_store_type_status` (`store_id`, `memory_type`, `status`),
  KEY `idx_agent_memories_source` (`source_type`, `source_id`),
  KEY `idx_agent_memories_deleted` (`deleted_at`),
  CONSTRAINT `ck_agent_memories_confidence` CHECK (`confidence` >= 0 AND `confidence` <= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 9. Knowledge documents
CREATE TABLE `knowledge_documents` (
  `id` CHAR(36) NOT NULL,
  `store_id` CHAR(36) NULL,
  `scope_key` VARCHAR(64) NOT NULL COMMENT 'GLOBAL for platform docs, store_id for store docs',
  `doc_type` VARCHAR(32) NOT NULL COMMENT 'POLICY/SOP/COMPLIANCE_RULE/MARKETING_RULE',
  `title` VARCHAR(255) NOT NULL,
  `version` VARCHAR(64) NOT NULL,
  `status` VARCHAR(16) NOT NULL COMMENT 'DRAFT/PUBLISHED/ARCHIVED; only PUBLISHED searchable',
  `effective_from` DATETIME(3) NULL,
  `effective_to` DATETIME(3) NULL,
  `source` VARCHAR(255) NULL,
  `checksum` CHAR(64) NOT NULL,
  `content` MEDIUMTEXT NOT NULL,
  `created_by` CHAR(36) NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_knowledge_documents_scope_type_title_version` (`scope_key`, `doc_type`, `title`, `version`),
  KEY `idx_knowledge_documents_store_status` (`store_id`, `status`),
  KEY `idx_knowledge_documents_scope_status_type` (`scope_key`, `status`, `doc_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 10. Knowledge chunks
CREATE TABLE `knowledge_chunks` (
  `id` CHAR(36) NOT NULL,
  `document_id` CHAR(36) NOT NULL,
  `chunk_no` INT NOT NULL,
  `content` TEXT NOT NULL,
  `token_count` INT NOT NULL DEFAULT 0,
  `embedding_id` VARCHAR(128) NULL COMMENT 'Qdrant point id',
  `vector_status` VARCHAR(16) NOT NULL COMMENT 'PENDING/INDEXED/FAILED',
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_knowledge_chunks_document_chunk` (`document_id`, `chunk_no`),
  KEY `idx_knowledge_chunks_vector_status` (`vector_status`),
  KEY `idx_knowledge_chunks_embedding` (`embedding_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 11. Knowledge ingest jobs
CREATE TABLE `knowledge_ingest_jobs` (
  `id` CHAR(36) NOT NULL,
  `document_id` CHAR(36) NOT NULL,
  `action` VARCHAR(16) NOT NULL COMMENT 'INGEST/REINDEX/ARCHIVE',
  `status` VARCHAR(16) NOT NULL COMMENT 'PENDING/RUNNING/SUCCEEDED/FAILED',
  `error_message` TEXT NULL,
  `started_at` DATETIME(3) NULL,
  `finished_at` DATETIME(3) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_knowledge_ingest_jobs_document_status` (`document_id`, `status`),
  KEY `idx_knowledge_ingest_jobs_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 12. Evaluation cases
CREATE TABLE `eval_cases` (
  `id` CHAR(36) NOT NULL,
  `dataset_version` VARCHAR(64) NOT NULL,
  `case_key` VARCHAR(128) NOT NULL,
  `category` VARCHAR(32) NOT NULL COMMENT 'PRODUCT/INVENTORY/ADS/SUPPORT/ANOMALY/MARKETING',
  `split` VARCHAR(16) NOT NULL COMMENT 'DEV/HOLDOUT',
  `execution_mode` VARCHAR(16) NOT NULL DEFAULT 'SINGLE' COMMENT 'SINGLE/MULTI',
  `case_json` JSON NOT NULL,
  `tags_json` JSON NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_eval_cases_dataset_case_key` (`dataset_version`, `case_key`),
  KEY `idx_eval_cases_dataset_category_split` (`dataset_version`, `category`, `split`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 13. Evaluation runs
CREATE TABLE `eval_runs` (
  `id` CHAR(36) NOT NULL,
  `dataset_version` VARCHAR(64) NOT NULL,
  `model` VARCHAR(128) NULL,
  `prompt_version` VARCHAR(64) NULL,
  `harness_version` VARCHAR(64) NULL,
  `code_version` VARCHAR(128) NULL,
  `repeat_count` INT NOT NULL DEFAULT 1,
  `status` VARCHAR(16) NOT NULL COMMENT 'PENDING/RUNNING/COMPLETED/FAILED/CANCELLED',
  `metrics_json` JSON NULL,
  `started_at` DATETIME(3) NULL,
  `finished_at` DATETIME(3) NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_eval_runs_dataset_created` (`dataset_version`, `created_at`),
  KEY `idx_eval_runs_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 14. Evaluation results
CREATE TABLE `eval_results` (
  `id` CHAR(36) NOT NULL,
  `eval_run_id` CHAR(36) NOT NULL,
  `case_id` CHAR(36) NOT NULL COMMENT 'FK to eval_cases.id, not Case JSON case_key',
  `repeat_no` INT NOT NULL,
  `agent_run_id` CHAR(36) NULL,
  `passed` TINYINT(1) NOT NULL DEFAULT 0 COMMENT 'true only when all mandatory checks pass',
  `checks_json` JSON NULL,
  `failure_type` VARCHAR(64) NULL,
  `total_tokens` INT NOT NULL DEFAULT 0,
  `cost_microcents` BIGINT NOT NULL DEFAULT 0,
  `latency_ms` INT NOT NULL DEFAULT 0,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_eval_results_run_case_repeat` (`eval_run_id`, `case_id`, `repeat_no`),
  KEY `idx_eval_results_run_passed` (`eval_run_id`, `passed`),
  KEY `idx_eval_results_agent_run` (`agent_run_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 15. Versioned prompts / tool descriptions / rubrics
CREATE TABLE `prompt_versions` (
  `id` CHAR(36) NOT NULL,
  `prompt_key` VARCHAR(128) NOT NULL,
  `version` VARCHAR(64) NOT NULL,
  `sha256` CHAR(64) NOT NULL,
  `content` MEDIUMTEXT NOT NULL,
  `created_at` DATETIME(3) NOT NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_prompt_versions_key_version` (`prompt_key`, `version`),
  KEY `idx_prompt_versions_key` (`prompt_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
