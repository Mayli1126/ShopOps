from __future__ import annotations

import json
from pathlib import Path

import pytest

from app.core.errors import AppError
from app.memory.service import MemoryService
from app.policy.policy import (
    PolicyEngine,
    canonical_args_hash,
    classify_failure,
    validate_tool_arguments,
)
from app.runtime.credentials import CredentialDecryptionError, TokenCipher
from app.runtime.state_machine import (
    ALLOWED_TRANSITIONS,
    RUN_STATES,
    TERMINAL_REASONS,
    TERMINAL_STATES,
    IllegalTransitionError,
    assert_transition,
)
from app.tools.registry import load_tool_registry, ToolMetadata

SPEC_STATES = Path(__file__).resolve().parents[2] / "specs" / "state-machines" / "agent-states.json"
PRODUCT_ID = "11111111-1111-7111-8111-111111111111"


def test_canonical_args_hash_is_order_independent() -> None:
    first = canonical_args_hash({"b": 2, "a": {"y": 1, "x": 2}})
    second = canonical_args_hash({"a": {"x": 2, "y": 1}, "b": 2})
    assert first == second
    assert len(first) == 64
    assert canonical_args_hash({"a": 1}) != canonical_args_hash({"a": 2})


def test_policy_precheck_roles_schema_and_identity_fields() -> None:
    registry = load_tool_registry()
    policy = PolicyEngine(registry)
    tool = registry.require("propose_purchase_order")
    ok = policy.precheck(
        tool,
        {
            "sku_id": PRODUCT_ID,
            "quantity": 3,
            "supplier": "供应商",
            "expected_at": "2026-12-31T00:00:00Z",
        },
        ["OPS"],
    )
    assert ok.allowed is True
    assert ok.requires_human is True
    assert ok.hitl_mode == "APPROVAL"

    denied = policy.precheck(
        tool,
        {"sku_id": PRODUCT_ID, "quantity": 3, "supplier": "供应商", "expected_at": "2026-12-31T00:00:00Z"},
        ["CS"],
    )
    assert denied.allowed is False
    assert denied.code.value == "FORBIDDEN"

    identity = policy.precheck(tool, {"sku_id": PRODUCT_ID, "quantity": 3, "supplier": "s", "expected_at": "2026-12-31T00:00:00Z", "store_id": "x"}, ["OPS"])
    assert identity.allowed is False
    assert identity.code.value == "VALIDATION_ERROR"

    invalid_uuid_tool = registry.require("get_product")
    invalid_args = {"product_id": "not-a-uuid"}
    with pytest.raises(AppError) as exc:
        validate_tool_arguments(invalid_uuid_tool, invalid_args)
    assert exc.value.code.value == "VALIDATION_ERROR"

    missing = policy.precheck(registry.require("get_product"), {}, ["OPS"])
    assert missing.allowed is False
    assert missing.code.value == "VALIDATION_ERROR"

    # Expert domain/allowlist subset.
    scoped = PolicyEngine(registry, expert_allowlist=["get_product"])
    assert scoped.precheck(registry.require("generate_listing"), {"product_id": PRODUCT_ID}, ["OPS"]).allowed is False
    assert scoped.precheck(registry.require("get_product"), {"product_id": PRODUCT_ID}, ["OPS"]).allowed is True


def test_failure_classification_matches_contract_mapping() -> None:
    assert classify_failure("FORBIDDEN") == "POLICY_DENIED"
    assert classify_failure("CROSS_STORE_ACCESS") == "POLICY_DENIED"
    assert classify_failure("APPROVAL_REQUIRED") == "APPROVAL_REQUIRED"
    assert classify_failure("APPROVAL_REJECTED") == "APPROVAL_REJECTED"
    assert classify_failure("APPROVAL_EXPIRED") == "APPROVAL_REJECTED"
    assert classify_failure("APPROVAL_PARAMS_CHANGED") == "STATE_CONFLICT"
    assert classify_failure("APPROVAL_EXECUTION_FAILED") == "EXECUTION_FAILED"
    assert classify_failure("MODEL_FORMAT") == "MODEL_FORMAT"
    assert classify_failure("MODEL_TIMEOUT") == "MODEL_TIMEOUT"
    assert classify_failure("TOOL_TIMEOUT") == "TOOL_TIMEOUT"
    assert classify_failure("DELEGATION_EXPIRED") == "DELEGATION_EXPIRED"
    assert classify_failure("RAG_NO_ANSWER") == "RAG_NO_ANSWER"
    assert classify_failure("VALIDATION_ERROR", stage="tool_args") == "TOOL_ARGS"
    assert classify_failure("VALIDATION_ERROR", stage="intent") == "INTENT_ERROR"
    assert classify_failure("INTERNAL_ERROR", terminal_reason="BUDGET_EXCEEDED") == "BUDGET_EXCEEDED"
    assert classify_failure(None, terminal_reason="MANUAL_TAKEOVER") == "MANUAL_TAKEOVER"


def test_token_cipher_round_trip_and_wrong_key_failure() -> None:
    cipher = TokenCipher("test-encryption-key")
    ciphertext = cipher.encrypt("delegated-token-secret")
    assert b"delegated-token-secret" not in ciphertext
    assert cipher.decrypt(ciphertext) == "delegated-token-secret"
    with pytest.raises(CredentialDecryptionError) as exc:
        TokenCipher("another-key").decrypt(ciphertext)
    assert exc.value.code.value == "INTERNAL_ERROR"


def test_state_machine_matches_frozen_spec() -> None:
    spec = json.loads(SPEC_STATES.read_text(encoding="utf-8"))
    machine = spec["machines"]["agent_run"]
    assert tuple(machine["states"]) == RUN_STATES
    assert set(machine["terminal"]) == TERMINAL_STATES
    assert set(spec["terminal_reasons"]) == TERMINAL_REASONS
    expected: dict[str, set[str]] = {state: set() for state in RUN_STATES}
    for transition in machine["transitions"]:
        expected[transition["from"]].add(transition["to"])
    for state in RUN_STATES:
        assert set(ALLOWED_TRANSITIONS[state]) == expected[state], state
    for state in TERMINAL_STATES:
        assert not ALLOWED_TRANSITIONS[state]
        with pytest.raises(IllegalTransitionError) as exc:
            assert_transition(state, "RUNNING")
        assert exc.value.code.value == "STATE_CONFLICT"
    assert_transition("PENDING", "RUNNING")
    with pytest.raises(IllegalTransitionError):
        assert_transition("PENDING", "SUCCEEDED")
    with pytest.raises(IllegalTransitionError):
        assert_transition("WAITING_APPROVAL", "FAILED")


def test_memory_service_store_isolation_version_and_soft_delete(db_session_factory) -> None:
    store_a = "aaaaaaaa-aaaa-7aaa-8aaa-aaaaaaaaaaaa"
    store_b = "bbbbbbbb-bbbb-7bbb-8bbb-bbbbbbbbbbbb"
    user = "cccccccc-cccc-7ccc-8ccc-cccccccccccc"
    with db_session_factory() as session:
        service = MemoryService(session)
        created = service.create(
            store_id=store_a,
            memory_type="STORE_PREFERENCE",
            content="补货偏好：优先本地供应商",
            source_type="RUN",
            source_id="run-1",
            confidence=0.9,
            created_by=user,
            status="PROPOSED",
        )
        session.commit()
        memory_id = created.id
        assert created.version == 0
        assert created.status == "PROPOSED"

        # Store isolation on get/list/update/delete.
        assert service.get(store_id=store_b, memory_id=memory_id) is None
        assert service.list(store_id=store_b) == []
        with pytest.raises(AppError) as not_found:
            service.update(
                store_id=store_b,
                memory_id=memory_id,
                expected_version=0,
                updated_by=user,
                content="hacked",
            )
        assert not_found.value.code.value == "NOT_FOUND"

        updated = service.update(
            store_id=store_a,
            memory_id=memory_id,
            expected_version=0,
            updated_by=user,
            status="ACTIVE",
            confidence=0.8,
        )
        session.commit()
        assert updated.version == 1
        assert updated.status == "ACTIVE"
        assert float(updated.confidence) == 0.8

        with pytest.raises(AppError) as conflict:
            service.update(
                store_id=store_a,
                memory_id=memory_id,
                expected_version=0,
                updated_by=user,
                content="stale",
            )
        assert conflict.value.code.value == "VERSION_CONFLICT"
        session.rollback()

        active = service.list_active(store_id=store_a)
        assert [row.id for row in active] == [memory_id]
        assert service.list_active(store_id=store_b) == []

        deleted = service.soft_delete(
            store_id=store_a,
            memory_id=memory_id,
            deleted_by=user,
            expected_version=1,
        )
        session.commit()
        assert deleted.version == 2
        assert deleted.deleted_at is not None
        assert deleted.status == "ARCHIVED"
        assert service.get(store_id=store_a, memory_id=memory_id) is None
        assert service.get(store_id=store_a, memory_id=memory_id, include_deleted=True) is not None
        assert service.list(store_id=store_a) == []
        assert service.list(store_id=store_a, include_deleted=True)[0].id == memory_id
        assert service.list_active(store_id=store_a) == []

        with pytest.raises(AppError) as invalid_confidence:
            service.create(
                store_id=store_a,
                memory_type="SESSION_NOTE",
                content="x",
                source_type="RUN",
                source_id="run-2",
                confidence=1.5,
                created_by=user,
            )
        assert invalid_confidence.value.code.value == "VALIDATION_ERROR"
