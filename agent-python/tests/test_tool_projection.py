"""Tests for structured tool result field projection and progressive disclosure."""
from __future__ import annotations

import json

from app.context.context_manager import compact_tool_content


def test_compact_tool_content_keeps_valid_json_and_pagination_hint():
    items = [
        {
            "id": f"id-{i}",
            "sku_id": f"sku-{i}",
            "sku_code": f"DEMO-S3-P{i:03d}-S1",
            "product_title": f"测试商品 {i}",
            "store_id": "01a2ab2d-1758-7061-8000-5c256b95413e",
            "available": 50 + i,
            "on_hand": 50 + i,
            "reserved": 0,
            "version": 2,
            "updated_at": "2026-12-25T03:09:50.784",
            "sellable_days": None,
            "alert_types": ["SLOW_MOVING"],
        }
        for i in range(50)
    ]
    raw = json.dumps({"status": "OK", "data": {"items": items, "total": 300, "page": 1, "page_size": 50}}, ensure_ascii=False)

    compacted = compact_tool_content(raw, max_chars=2500)
    assert len(compacted) <= 2500
    parsed = json.loads(compacted)  # must remain valid JSON, never cut mid-object
    data = parsed["data"]
    assert data["total"] == 300
    assert data["returned"] == len(data["items"])
    assert 1 <= data["returned"] <= 20
    assert data["has_more"] is True
    assert "300" in data["hint"]

    first = data["items"][0]
    assert first["sku_code"] == "DEMO-S3-P000-S1"
    assert first["sku_id"] == "sku-0"
    assert first["available"] == 50
    assert "store_id" not in first
    assert "updated_at" not in first
    assert "version" not in first
    assert "sellable_days" not in first  # None stripped
