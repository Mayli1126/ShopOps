"""Deterministic entity extraction for customer messages (no model dependency)."""
from __future__ import annotations

import re
from typing import Any

_UUID = r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
_UUID_RE = re.compile(_UUID)
_LABELED_PATTERNS: dict[str, tuple[re.Pattern[str], ...]] = {
    "ticket_id": (
        re.compile(rf"(?:工单\s*(?:ID|id|编号|号)?|ticket(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "order_id": (
        re.compile(rf"(?:订单\s*(?:ID|id|编号|号)?|order(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "product_id": (
        re.compile(rf"(?:(?:商品|产品)\s*(?:ID|id|编号|号)?|product(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "sku_id": (
        re.compile(rf"(?:sku(?:[_\s-]?id)?|规格\s*(?:ID|id|编号)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "refund_id": (
        re.compile(rf"(?:退款\s*(?:单)?\s*(?:ID|id|编号|号)?|refund(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
}
_ADDRESS_RE = re.compile(r"(?:收货地址|地址)\s*(?:改为|改成|修改为|换成|是|[:：])\s*([^\n，。；;]{1,200})")
_TRACKING_RE = re.compile(r"(?:运单号|物流单号|tracking[_\s-]?no)\s*[:：#=]?\s*([A-Za-z0-9_-]{6,64})", re.I)


def _canonical_uuid(value: str) -> str:
    return value.lower()


def extract_entities(text: str) -> dict[str, Any]:
    source = str(text or "")
    entities: dict[str, Any] = {}
    for key, patterns in _LABELED_PATTERNS.items():
        for pattern in patterns:
            match = pattern.search(source)
            if match:
                entities[key] = _canonical_uuid(match.group(1))
                break
    tracking = _TRACKING_RE.search(source)
    if tracking:
        entities["tracking_no"] = tracking.group(1)
    address = _ADDRESS_RE.search(source)
    if address:
        entities["address"] = address.group(1).strip()

    all_uuids: list[str] = []
    for match in _UUID_RE.finditer(source):
        value = _canonical_uuid(match.group(0))
        if value not in all_uuids:
            all_uuids.append(value)
    remaining = [value for value in all_uuids if value not in set(entities.values())]
    # Contextual assignment only when labels are absent and UUID count is unambiguous.
    if len(remaining) == 1:
        lone = remaining[0]
        if "ticket_id" not in entities and re.search(r"工单|客服|ticket", source, re.I):
            entities["ticket_id"] = lone
        elif "order_id" not in entities and "订单" in source:
            entities["order_id"] = lone
        elif "product_id" not in entities and ("商品" in source or "产品" in source):
            entities["product_id"] = lone
        elif "sku_id" not in entities and re.search(r"sku|规格", source, re.I):
            entities["sku_id"] = lone
    if all_uuids:
        entities["uuids"] = all_uuids
    return entities


__all__ = ["extract_entities"]
