"""Deterministic entity extraction for customer messages (no model dependency)."""
from __future__ import annotations

import json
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
    "campaign_id": (
        re.compile(rf"(?:(?:广告|推广)\s*(?:活动|计划)\s*(?:ID|id|编号|号)?|campaign(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "anomaly_id": (
        re.compile(rf"(?:(?:异常|异常工单|异常单)\s*(?:ID|id|编号|号)?|anomaly(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "activity_id": (
        re.compile(rf"(?:(?:秒杀\s*活动|活动|秒杀)\s*(?:ID|id|编号|号)?|flash[\s_-]*sale(?:[_\s-]?id)?|activity(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "coupon_id": (
        re.compile(rf"(?:(?:优惠券|券)\s*(?:ID|id|编号|号)?|coupon(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "batch_id": (
        re.compile(rf"(?:(?:导入\s*批次|批次)\s*(?:ID|id|编号|号)?|batch(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "finding_id": (
        re.compile(rf"(?:(?:异常发现|发现项|发现)\s*(?:ID|id|编号|号)?|finding(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
    "activity_item_id": (
        re.compile(rf"(?:(?:活动商品|活动\s*SKU)\s*(?:ID|id|编号|号)?|activity[\s_-]*item(?:[_\s-]?id)?)\s*[:：#=]?\s*({_UUID})", re.I),
    ),
}
_JSON_ENTITY_KEYS = frozenset({
    "ticket_id",
    "order_id",
    "product_id",
    "sku_id",
    "refund_id",
    "campaign_id",
    "anomaly_id",
    "activity_id",
    "coupon_id",
    "batch_id",
    "finding_id",
    "activity_item_id",
})
_ADDRESS_RE = re.compile(r"(?:收货地址|地址)\s*(?:改为|改成|修改为|换成|是|[:：])\s*([^\n，。；;]{1,200})")
_TRACKING_RE = re.compile(r"(?:运单号|物流单号|tracking[_\s-]?no)\s*[:：#=]?\s*([A-Za-z0-9_-]{6,64})", re.I)


def _canonical_uuid(value: str) -> str:
    return value.lower()


def _normalize_json_key(key: str) -> str:
    text = re.sub(r"(?<=[a-z0-9])(?=[A-Z])", "_", str(key or "").strip())
    return re.sub(r"[\s-]+", "_", text).lower()


def _scan_json_uuid_context(source: str) -> tuple[dict[str, str], set[str]]:
    """Read explicit entity keys from a JSON payload and reserve non-entity UUID fields."""

    decoder = json.JSONDecoder()
    parsed: dict[str, Any] | None = None
    for index, char in enumerate(source):
        if char != "{":
            continue
        try:
            candidate, _ = decoder.raw_decode(source[index:])
        except (json.JSONDecodeError, ValueError):
            continue
        if isinstance(candidate, dict):
            parsed = candidate
            break
    if parsed is None:
        return {}, set()
    entities: dict[str, str] = {}
    all_uuids: set[str] = set()

    def walk(value: Any) -> None:
        if isinstance(value, dict):
            for key, nested in value.items():
                if isinstance(nested, str):
                    match = _UUID_RE.fullmatch(nested.strip())
                    if match:
                        uuid_value = _canonical_uuid(match.group(0))
                        all_uuids.add(uuid_value)
                        normalized_key = _normalize_json_key(key)
                        if normalized_key in _JSON_ENTITY_KEYS:
                            entities[normalized_key] = uuid_value
                elif isinstance(nested, (dict, list)):
                    walk(nested)
        elif isinstance(value, list):
            for item in value:
                walk(item)

    walk(parsed)
    reserved = all_uuids - set(entities.values())
    return entities, reserved


def extract_entities(text: str) -> dict[str, Any]:
    source = str(text or "")
    entities: dict[str, Any] = {}
    for key, patterns in _LABELED_PATTERNS.items():
        for pattern in patterns:
            match = pattern.search(source)
            if match:
                entities[key] = _canonical_uuid(match.group(1))
                break
    json_entities, reserved_json_uuids = _scan_json_uuid_context(source)
    for key, value in json_entities.items():
        entities.setdefault(key, value)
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
    remaining = [
        value
        for value in all_uuids
        if value not in set(entities.values()) and value not in reserved_json_uuids
    ]
    # Contextual assignment only when labels are absent and UUID count is unambiguous.
    if len(remaining) == 1:
        lone = remaining[0]
        if "ticket_id" not in entities and re.search(r"工单|客服|ticket", source, re.I):
            entities["ticket_id"] = lone
        elif "order_id" not in entities and "订单" in source:
            entities["order_id"] = lone
        elif (
            "product_id" not in entities
            and ("商品" in source or "产品" in source)
            and not re.search(r"类目|category|sku|规格", source, re.I)
        ):
            entities["product_id"] = lone
        elif "sku_id" not in entities and re.search(r"sku|规格", source, re.I):
            entities["sku_id"] = lone
    visible_uuids = [value for value in all_uuids if value not in reserved_json_uuids]
    if visible_uuids:
        entities["uuids"] = visible_uuids
    return entities


__all__ = ["extract_entities"]
