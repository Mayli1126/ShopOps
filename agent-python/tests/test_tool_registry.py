from __future__ import annotations

import json
from pathlib import Path

import pytest

from app.tools.registry import ToolCatalogError, load_tool_registry, tool_domain


def _valid_tool(name: str = "sample_tool", **overrides):
    tool = {
        "name": name,
        "version": "2.1",
        "description": "sample tool",
        "handler": "JAVA",
        "access_type": "read",
        "risk_level": "low",
        "required_roles": ["OPS"],
        "hitl_mode": "NONE",
        "action_type": None,
        "timeout_ms": 5000,
        "retry_policy": {"mode": "READ_RETRY", "max_retries": 2, "backoff_ms": [200, 1000]},
        "idempotency_required": False,
        "error_types": ["TOOL_FAILED"],
        "input_schema": {
            "type": "object",
            "additionalProperties": False,
            "properties": {"product_id": {"type": "string", "format": "uuid"}},
            "required": ["product_id"],
        },
        "output_schema": {
            "type": "object",
            "required": ["status"],
            "properties": {"status": {"type": "string"}},
        },
    }
    tool.update(overrides)
    return tool


def test_catalog_loads_all_62_tools_with_deterministic_hash() -> None:
    first = load_tool_registry()
    second = load_tool_registry()
    assert len(first) == 62
    assert len(first.catalog_hash) == 64
    assert first.catalog_hash == second.catalog_hash
    assert first.harness_version == second.harness_version
    assert first.harness_version.startswith("tools-")
    names = [tool.name for tool in first.all_tools()]
    assert len(names) == len(set(names))
    assert "propose_purchase_order" in names
    assert "generate_listing" in names
    assert "search_policy" in names
    assert "search_sop" in names
    purchase_tool = first.require("propose_purchase_order")
    assert set(purchase_tool.input_schema["required"]) == {
        "sku_id",
        "quantity",
        "supplier",
        "expected_at",
    }
    assert len(purchase_tool.input_schema["required"]) == 4


def test_registry_filters_by_roles_domain_and_expert_allowlist() -> None:
    registry = load_tool_registry()
    ops_tools = registry.filter_tools(["OPS"])
    cs_tools = registry.filter_tools(["CS"])
    assert len(ops_tools) == 62
    assert {tool.name for tool in cs_tools} <= {tool.name for tool in ops_tools}
    assert "propose_purchase_order" not in {tool.name for tool in cs_tools}
    assert "get_product" in {tool.name for tool in cs_tools}

    inventory_tools = registry.filter_tools(["STORE_ADMIN"], domains=["INVENTORY"])
    assert inventory_tools
    assert all(tool_domain(tool.name) == "INVENTORY" for tool in inventory_tools)

    allowlisted = registry.filter_tools(["OPS"], expert_allowlist=["generate_listing", "get_order_detail"])
    assert {tool.name for tool in allowlisted} == {"generate_listing", "get_order_detail"}

    model_defs = registry.model_tool_definitions(allowlisted)
    assert {item.name for item in model_defs} == {"generate_listing", "get_order_detail"}
    assert all(item.parameters.get("type") == "object" for item in model_defs)

    # Empty/unknown roles expose no tools (subset for Context only).
    assert registry.filter_tools([]) == []
    assert registry.filter_tools(["CONSUMER"]) == []


def test_native_tools_are_only_read_or_compute() -> None:
    registry = load_tool_registry()
    native = [tool for tool in registry.all_tools() if tool.handler == "AGENT_NATIVE"]
    assert {tool.name for tool in native} == {"generate_listing", "search_policy", "search_sop"}
    assert all(tool.access_type in {"read", "compute"} for tool in native)
    assert all(tool.hitl_mode == "NONE" for tool in native)


def test_invalid_metadata_or_schema_fails_catalog_load(tmp_path: Path) -> None:
    directory = tmp_path / "tools"
    directory.mkdir()
    bad = _valid_tool()
    del bad["required_roles"]
    (directory / "sample_tool.json").write_text(json.dumps(bad), encoding="utf-8")
    with pytest.raises(ToolCatalogError):
        load_tool_registry(directory)

    bad_schema = _valid_tool(input_schema={"type": "array"})
    (directory / "sample_tool.json").write_text(json.dumps(bad_schema), encoding="utf-8")
    with pytest.raises(ToolCatalogError):
        load_tool_registry(directory)

    identity_field = _valid_tool(
        input_schema={
            "type": "object",
            "properties": {"user_id": {"type": "string"}},
            "required": ["user_id"],
        }
    )
    (directory / "sample_tool.json").write_text(json.dumps(identity_field), encoding="utf-8")
    with pytest.raises(ToolCatalogError):
        load_tool_registry(directory)


def test_duplicate_definition_and_filename_mismatch_fail(tmp_path: Path) -> None:
    directory = tmp_path / "tools"
    directory.mkdir()
    tool = _valid_tool()
    (directory / "sample_tool.json").write_text(json.dumps([tool, tool]), encoding="utf-8")
    with pytest.raises(ToolCatalogError):
        load_tool_registry(directory)

    directory2 = tmp_path / "tools2"
    directory2.mkdir()
    (directory2 / "other_name.json").write_text(json.dumps(tool), encoding="utf-8")
    with pytest.raises(ToolCatalogError):
        load_tool_registry(directory2)

    with pytest.raises(ToolCatalogError):
        load_tool_registry(tmp_path / "missing")
