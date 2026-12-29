"""Deterministic structured action extraction for multi-agent supervisor proposals.

Only HITL write actions (APPROVAL / CONFIRMATION) are extracted; direct writes are
never proposed by the supervisor. All arguments are schema-validated before use.
"""
from __future__ import annotations

import json
import re
from typing import Any

from app.intent.entities import extract_entities
from app.policy.policy import ToolPolicyError, canonical_args_hash, validate_tool_arguments
from app.tools.registry import ToolRegistry
from app.workflows.domain_base import (
    collect_uuid_values,
    extract_int,
    extract_iso_datetime,
    extract_json_payload,
    extract_labeled_text,
    extract_labeled_uuid,
    first_uuid_text,
    is_uuid_text,
    pick,
)


def _price_cents(goal: str, payload: dict[str, Any]) -> int | None:
    for key in ("new_price_cents", "price_cents"):
        if isinstance(payload.get(key), int):
            return int(payload[key])
    cents = extract_int(goal, (r"new_price_cents", r"价格（分）", r"价格\\(分\\)"))
    if cents is not None:
        return cents
    match = re.search(r"(?:新价格|价格|单价|售价)\s*(?:为|是|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", goal)
    if match:
        return int(round(float(match.group(1)) * 100))
    return extract_int(goal, (r"新价格", r"价格", r"单价", r"售价"))


def _budget_cents(goal: str, payload: dict[str, Any]) -> int | None:
    if isinstance(payload.get("new_budget_cents"), int):
        return int(payload["new_budget_cents"])
    cents = extract_int(goal, (r"new_budget_cents", r"新预算（分）", r"预算（分）"))
    if cents is not None:
        return cents
    match = re.search(r"(?:新预算|预算)\s*(?:调整|修改|变更|设置)?\s*(?:为|到|至|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", goal)
    if match:
        return int(round(float(match.group(1)) * 100))
    match = re.search(r"预算\s*(?:调整|修改|变更|设置)?\s*(?:为|到|至|[:：=])?\s*(\d+)", goal)
    if match:
        return int(match.group(1))
    return extract_int(goal, (r"新预算", r"预算", r"new_budget"))


def _delta_value(goal: str, payload: dict[str, Any]) -> int | None:
    if isinstance(payload.get("delta"), int):
        return int(payload["delta"])
    value = extract_int(goal, (r"调整数量", r"调整库存", r"库存调整", r"delta", r"增减数量", r"变动数量"))
    if value is not None:
        return value
    match = re.search(r"(?:库存|数量|调整)\s*(?:数量)?\s*[:：=]?\s*([+-]\d+)", goal)
    if match:
        return int(match.group(1))
    decrease = extract_int(goal, (r"减少", r"扣减"))
    if decrease is not None:
        return -abs(int(decrease))
    increase = extract_int(goal, (r"增加", r"补入"))
    if increase is not None:
        return abs(int(increase))
    return None


def _reason_text(goal: str, payload: dict[str, Any], default: str) -> str:
    if isinstance(payload.get("reason"), str) and payload["reason"].strip():
        return str(payload["reason"]).strip()
    return str(extract_labeled_text(goal, (r"原因", r"reason")) or default).strip()


def action_domain(tool_name: str) -> str:
    if tool_name.startswith(("propose_product", "create_product", "update_product")):
        return "product"
    if tool_name in {"propose_purchase_order", "propose_inventory_adjustment"}:
        return "inventory"
    if tool_name.startswith(("propose_campaign", "resume_ad_", "import_ads", "pause_ad_")):
        return "ads"
    if any(token in tool_name for token in ("flash_sale", "coupon")):
        return "marketing"
    if tool_name in {
        "propose_refund", "propose_compensation", "propose_reship",
        "expedite_warehouse", "contact_customer", "mark_order_risk",
    }:
        return "order"
    if tool_name in {"send_customer_reply", "transfer_to_human"}:
        return "customer"
    return "order"


def _make_action(
    *,
    goal: str,
    registry: ToolRegistry,
    tool_name: str,
    args: dict[str, Any],
    reason: str,
    source: str = "goal",
) -> dict[str, Any] | None:
    tool = registry.get(tool_name)
    if tool is None or tool.hitl_mode not in {"APPROVAL", "CONFIRMATION"}:
        return None
    try:
        validate_tool_arguments(tool, args)
    except ToolPolicyError:
        return None
    return {
        "tool_name": tool.name,
        "action_type": tool.action_type or tool.name,
        "args": args,
        "hitl_mode": tool.hitl_mode,
        "requires_approval": True,
        "required_roles": list(tool.required_roles),
        "domain": action_domain(tool.name),
        "reason": reason,
        "source": source,
        "args_hash": canonical_args_hash(args),
    }


def _ids(goal: str, payload: dict[str, Any]) -> dict[str, Any]:
    entities = extract_entities(goal)
    for key, value in entities.items():
        if key in payload and isinstance(payload[key], str) and payload[key]:
            entities[key] = payload[key]
    if isinstance(payload.get("product_id"), str):
        entities["product_id"] = payload["product_id"]
    if isinstance(payload.get("sku_id"), str):
        entities["sku_id"] = payload["sku_id"]
    if isinstance(payload.get("campaign_id"), str):
        entities["campaign_id"] = payload["campaign_id"]
    if isinstance(payload.get("activity_id"), str):
        entities["activity_id"] = payload["activity_id"]
    if isinstance(payload.get("coupon_id"), str):
        entities["coupon_id"] = payload["coupon_id"]
    if isinstance(payload.get("order_id"), str):
        entities["order_id"] = payload["order_id"]
    if isinstance(payload.get("anomaly_id"), str):
        entities["anomaly_id"] = payload["anomaly_id"]
    if isinstance(payload.get("batch_id"), str):
        entities["batch_id"] = payload["batch_id"]
    return entities


def extract_goal_actions(
    goal: str,
    registry: ToolRegistry,
    *,
    source: str = "goal",
    payload: dict[str, Any] | None = None,
) -> list[dict[str, Any]]:
    text = str(goal or "")
    lowered = text.lower()
    data = payload if isinstance(payload, dict) else (extract_json_payload(text) or {})
    entities = _ids(text, data)
    product_id = str(entities.get("product_id") or "")
    sku_id = str(entities.get("sku_id") or "")
    campaign_id = str(entities.get("campaign_id") or "")
    activity_id = str(entities.get("activity_id") or "")
    coupon_id = str(entities.get("coupon_id") or "")
    order_id = str(entities.get("order_id") or "")
    anomaly_id = str(entities.get("anomaly_id") or "")
    batch_id = str(entities.get("batch_id") or "")
    if not product_id and not sku_id:
        blocked = collect_uuid_values(data, exclude_keys=("product_id",))
        for key, value in entities.items():
            if key != "uuids" and isinstance(value, str) and is_uuid_text(value):
                blocked.add(value.lower())
        if not any(
            word in text
            for word in ("广告", "活动", "优惠券", "订单", "异常", "批次", "创建草稿", "创建商品草稿", "商品草稿", "商品列表", "查询商品", "list_products")
        ):
            candidate = first_uuid_text(text, exclude=blocked)
            if candidate:
                product_id = candidate
    actions: list[dict[str, Any]] = []

    def add(tool_name: str, args: dict[str, Any], reason: str) -> None:
        action = _make_action(
            goal=text, registry=registry, tool_name=tool_name, args=args, reason=reason, source=source
        )
        if action is not None:
            actions.append(action)

    # ---- product ----
    if product_id and is_uuid_text(product_id):
        advisory_publish = any(
            phrase in text
            for phrase in ("商品发布合规", "发布合规", "发布策略", "发布方案", "发布风险", "发布建议", "发布分析")
        )
        if not advisory_publish and (
            any(word in text for word in ("发布商品", "商品发布", "上架商品", "商品上架"))
            or (
                "发布" in text and "商品" in text and "下架" not in text and "回滚" not in text and "改价" not in text
            )
        ):
            args: dict[str, Any] = {"product_id": product_id}
            version_no = extract_int(text, (r"version_no", r"版本号", r"商品版本"))
            expected = extract_int(text, (r"expected_version", r"期望版本"))
            if version_no is not None:
                args["version_no"] = version_no
            if expected is not None:
                args["expected_version"] = expected
            add("propose_product_publish", args, "商品发布需审批后由主管统一提案")
        if any(word in text for word in ("改价", "调价", "价格调整", "调整价格", "调整商品价格")):
            price = _price_cents(text, data)
            price_sku = sku_id or str(extract_labeled_uuid(text, (r"sku\\s*(?:ID|id|编号)?",)) or "")
            if price_sku and is_uuid_text(price_sku) and price is not None:
                args = {"product_id": product_id, "sku_prices": [{"sku_id": price_sku, "new_price_cents": int(price)}]}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add("propose_product_price_change", args, "商品改价需审批后由主管统一提案")
        if any(word in text for word in ("下架商品", "商品下架", "下架")) and "重新上架" not in text:
            args = {"product_id": product_id}
            expected = extract_int(text, (r"expected_version", r"期望版本"))
            if expected is not None:
                args["expected_version"] = expected
            add("propose_product_offline", args, "商品下架需审批后由主管统一提案")
        if "回滚" in text:
            target = data.get("target_version_no") if isinstance(data.get("target_version_no"), int) else extract_int(
                text, (r"target_version_no", r"目标版本号?", r"回滚到版本", r"回滚版本")
            )
            if target is None:
                match = re.search(r"(?:到|至)\s*版本\s*[:：=]?\s*(\d+)", text)
                if match:
                    target = int(match.group(1))
            if target is not None:
                args = {"product_id": product_id, "target_version_no": int(target)}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add("propose_product_rollback", args, "商品版本回滚需审批后由主管统一提案")
    if any(word in text for word in ("创建商品", "新建商品", "创建商品草稿", "创建草稿")) and "商品" in text:
        title = data.get("title") or extract_labeled_text(text, (r"标题", r"title"))
        if isinstance(title, str) and title.strip():
            args = {"title": title.strip()}
            for key in ("spu_code", "category_id", "brand", "description"):
                if data.get(key):
                    args[key] = data[key]
            for key in ("selling_points", "images", "skus"):
                if isinstance(data.get(key), list):
                    args[key] = data[key]
            add("create_product_draft", args, "商品草稿写入需确认后由主管统一提案")
    if product_id and is_uuid_text(product_id) and any(
        word in text for word in ("更新商品草稿", "修改商品草稿", "更新商品", "修改商品")
    ):
        args = {"product_id": product_id}
        title = data.get("title") or extract_labeled_text(text, (r"标题", r"title"))
        if isinstance(title, str) and title.strip():
            args["title"] = title.strip()
        expected = extract_int(text, (r"expected_version", r"期望版本"))
        if expected is not None:
            args["expected_version"] = expected
        for key in ("brand", "description"):
            if data.get(key):
                args[key] = data[key]
        add("update_product_draft", args, "商品草稿更新需确认后由主管统一提案")

    # ---- inventory ----
    if sku_id and is_uuid_text(sku_id):
        wants_adjust = any(word in text for word in ("库存调整", "调整库存", "盘点修正", "库存修正")) or (
            "调整" in text and "库存" in text
        )
        if wants_adjust:
            delta = _delta_value(text, data)
            reason = extract_labeled_text(text, (r"原因", r"reason"))
            if delta is not None and int(delta) != 0 and reason:
                args = {"sku_id": sku_id, "delta": int(delta), "reason": str(reason)}
                expected_version = extract_int(text, (r"expected_inventory_version", r"库存版本"))
                if expected_version is not None:
                    args["expected_inventory_version"] = expected_version
                add("propose_inventory_adjustment", args, "库存调整需审批后由主管统一提案")
        has_quantity = extract_int(text, (r"采购数量", r"补货数量", r"数量", r"quantity", r"qty")) is not None
        wants_purchase = any(
            word in text for word in ("采购单", "采购提案", "提交采购", "创建采购", "采购订单", "补货采购")
        ) or (
            ("采购" in text or "补货" in text)
            and (has_quantity or "供应商" in text or "supplier" in lowered)
            and not any(word in text for word in ("建议", "分析", "预测"))
        )
        if wants_purchase:
            quantity = data.get("quantity") if isinstance(data.get("quantity"), int) else extract_int(
                text, (r"采购数量", r"补货数量", r"数量", r"quantity", r"qty")
            )
            supplier = data.get("supplier") or extract_labeled_text(text, (r"供应商", r"supplier"))
            expected_at = data.get("expected_at") if isinstance(data.get("expected_at"), str) else None
            if not expected_at:
                expected_at = extract_iso_datetime(
                    text, (r"预计到货", r"到货时间", r"到货日期", r"交期", r"expected_at", r"expectedAt")
                )
            if not expected_at:
                match = re.search(
                    r"20\\d{2}-\\d{2}-\\d{2}(?:[T ]\\d{2}:\\d{2}(?::\\d{2})?(?:Z|[+-]\\d{2}:?\\d{2})?)?", text
                )
                if match:
                    from app.workflows.domain_base import normalize_datetime_token

                    expected_at = normalize_datetime_token(match.group(0))
            if quantity and int(quantity) > 0 and supplier and expected_at:
                add(
                    "propose_purchase_order",
                    {"sku_id": sku_id, "quantity": int(quantity), "supplier": str(supplier), "expected_at": expected_at},
                    "采购单需审批后由主管统一提案",
                )

    # ---- ads ----
    if campaign_id and is_uuid_text(campaign_id):
        if any(word in text for word in ("暂停广告", "pause_ad", "暂停投放")):
            args = {"campaign_id": campaign_id}
            expected = extract_int(text, (r"expected_version", r"期望版本"))
            if expected is not None:
                args["expected_version"] = expected
            add("propose_campaign_pause", args, "暂停广告活动需审批后由主管统一提案")
        if "预算" in text:
            budget = _budget_cents(text, data)
            if budget is not None and budget > 0:
                args = {"campaign_id": campaign_id, "new_budget_cents": int(budget)}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add("propose_campaign_budget_change", args, "广告预算调整需审批后由主管统一提案")
        if any(word in text for word in ("恢复广告", "启用广告", "resume_ad")):
            args = {"campaign_id": campaign_id}
            expected = extract_int(text, (r"expected_version", r"期望版本"))
            if expected is not None:
                args["expected_version"] = expected
            add("resume_ad_campaign", args, "恢复广告活动需确认后由主管统一提案")
    if batch_id and is_uuid_text(batch_id) and any(
        word in text for word in ("导入广告", "广告导入", "import_ads", "导入CSV", "导入 CSV")
    ):
        mode = data.get("import_mode")
        if isinstance(mode, str):
            mode = mode.upper().strip()
        if mode not in {"REJECT_DUPLICATE", "OVERWRITE", "APPEND_NEW_ONLY"}:
            mode_text = extract_labeled_text(text, (r"导入模式", r"import_mode", r"模式"))
            if mode_text and mode_text.upper().strip() in {"REJECT_DUPLICATE", "OVERWRITE", "APPEND_NEW_ONLY"}:
                mode = mode_text.upper().strip()
            elif "覆盖" in text or "overwrite" in lowered:
                mode = "OVERWRITE"
            elif "仅新增" in text or "append" in lowered:
                mode = "APPEND_NEW_ONLY"
            else:
                mode = "REJECT_DUPLICATE"
        add("import_ads_csv", {"batch_id": batch_id, "import_mode": mode}, "广告 CSV 导入需确认后由主管统一提案")

    # ---- marketing ----
    if activity_id and is_uuid_text(activity_id):
        if (
            any(word in text for word in ("发布秒杀", "秒杀发布", "发布活动"))
            or ("发布" in text and ("秒杀" in text or "flash" in lowered))
        ) and "取消" not in text and "暂停" not in text and "结束" not in text and "库存" not in text and not any(
            phrase in text for phrase in ("发布策略", "发布方案", "发布合规", "发布风险", "发布建议", "发布分析")
        ):
            args = {"activity_id": activity_id}
            expected = extract_int(text, (r"expected_version", r"期望版本"))
            if expected is not None:
                args["expected_version"] = expected
            add("propose_flash_sale_publish", args, "秒杀活动发布需审批后由主管统一提案")
        if ("增加" in text and "库存" in text and ("秒杀" in text or "活动" in text)):
            items = data.get("items")
            if not isinstance(items, list) or not items:
                item_id = str(entities.get("activity_item_id") or "") or extract_labeled_uuid(
                    text, (r"活动商品\\s*(?:ID|id|编号)?", r"activity_item_id")
                )
                delta = extract_int(text, (r"增加库存", r"库存增量", r"delta", r"增加数量"))
                if item_id and delta and delta > 0:
                    items = [{"activity_item_id": item_id, "delta": int(delta)}]
            if isinstance(items, list) and items:
                args = {"activity_id": activity_id, "items": items}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add("propose_flash_sale_stock_increase", args, "增加秒杀库存需审批后由主管统一提案")
        for keyword, tool_name, action_label in (
            ("暂停", "pause_flash_sale", "暂停"),
            ("恢复", "resume_flash_sale", "恢复"),
            ("结束", "end_flash_sale", "结束"),
        ):
            if keyword in text and ("秒杀" in text or "活动" in text) and "发布" not in text:
                args = {"activity_id": activity_id}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add(tool_name, args, f"秒杀活动{action_label}需确认后由主管统一提案")
    if coupon_id and is_uuid_text(coupon_id):
        if "增加" in text and any(word in text for word in ("发放", "数量", "库存")):
            delta = data.get("delta") if isinstance(data.get("delta"), int) else extract_int(
                text, (r"增加数量", r"增加发放", r"delta", r"增量", r"发放数量", r"数量")
            )
            if delta and int(delta) > 0:
                args = {"coupon_id": coupon_id, "delta": int(delta)}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add("propose_coupon_quantity_increase", args, "增加优惠券数量需审批后由主管统一提案")
        if any(word in text for word in ("发布", "上架")) and "优惠券" in text and not any(
            phrase in text for phrase in ("发布策略", "发布方案", "发布合规", "发布风险", "发布建议", "发布分析")
        ):
            args = {"coupon_id": coupon_id}
            expected = extract_int(text, (r"expected_version", r"期望版本"))
            if expected is not None:
                args["expected_version"] = expected
            add("propose_coupon_publish", args, "优惠券发布需审批后由主管统一提案")
        for keyword, tool_name, action_label in (
            ("暂停", "pause_coupon", "暂停"),
            ("恢复", "resume_coupon", "恢复"),
            ("结束", "end_coupon", "结束"),
        ):
            if keyword in text and "优惠券" in text:
                args = {"coupon_id": coupon_id}
                expected = extract_int(text, (r"expected_version", r"期望版本"))
                if expected is not None:
                    args["expected_version"] = expected
                add(tool_name, args, f"优惠券{action_label}需确认后由主管统一提案")

    # ---- order / anomaly / customer ----
    if order_id and is_uuid_text(order_id):
        if any(word in text for word in ("加急", "催仓", "催发货")):
            args = {"order_id": order_id, "reason": _reason_text(text, data, "异常订单加急处理")}
            if anomaly_id and is_uuid_text(anomaly_id):
                args["anomaly_id"] = anomaly_id
            add("expedite_warehouse", args, "仓库加急需确认后由主管统一提案")
        if any(word in text for word in ("联系客户", "通知客户")):
            content = data.get("content") or extract_labeled_text(
                text, (r"通知内容", r"消息内容", r"内容", r"content")
            )
            args = {
                "order_id": order_id,
                "content": str(content or "您好，您的订单出现异常，我们已记录并正在处理，请留意后续通知。"),
            }
            if anomaly_id and is_uuid_text(anomaly_id):
                args["anomaly_id"] = anomaly_id
            add("contact_customer", args, "联系客户需确认后由主管统一提案")
        if any(word in text for word in ("标记风险", "风险标记")) or ("标记" in text and "风险" in text):
            risk_level = str(data.get("risk_level") or "").upper()
            if risk_level not in {"LOW", "MEDIUM", "HIGH"}:
                match = re.search(r"(高风险|中风险|低风险|HIGH|MEDIUM|LOW)", text, re.I)
                token = match.group(1).upper() if match else "MEDIUM"
                risk_level = {"高风险": "HIGH", "中风险": "MEDIUM", "低风险": "LOW"}.get(token, token)
            args = {
                "order_id": order_id,
                "risk_level": risk_level,
                "reason": _reason_text(text, data, "异常订单风险标记"),
            }
            add("mark_order_risk", args, "标记订单风险需确认后由主管统一提案")
        if "补偿" in text or "赔付" in text:
            amount = data.get("amount_cents") if isinstance(data.get("amount_cents"), int) else None
            if amount is None:
                amount = extract_int(text, (r"amount_cents", r"补偿金额（分）", r"赔付金额（分）"))
            if amount is None:
                match = re.search(r"(?:补偿|赔付)\s*(?:金额)?\s*(?:为|是|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", text)
                if match:
                    amount = int(round(float(match.group(1)) * 100))
            if amount is None:
                amount = extract_int(text, (r"补偿金额", r"赔付金额", r"金额", r"amount"))
            if amount and int(amount) > 0:
                reason_code = str(data.get("reason_code") or "").upper()
                if reason_code not in {
                    "BUYER_REMORSE", "QUALITY_ISSUE", "WRONG_ITEM", "LATE_DELIVERY", "MERCHANT_FAULT", "OTHER"
                }:
                    reason_code = "OTHER"
                add(
                    "propose_compensation",
                    {"order_id": order_id, "amount_cents": int(amount), "reason_code": reason_code},
                    "补偿需审批后由主管统一提案",
                )
        if "退款" in text and not any(word in text for word in ("退款政策", "退款规则")):
            raw_items = data.get("items") if isinstance(data.get("items"), list) else []
            items: list[str] = []
            for item in raw_items:
                if isinstance(item, str) and is_uuid_text(item):
                    items.append(item)
                elif isinstance(item, dict):
                    candidate = str(pick(item, "order_item_id", "item_id", "id", default="") or "")
                    if is_uuid_text(candidate):
                        items.append(candidate)
            if items:
                refund_type = "RETURN_REFUND" if "退货" in text else "REFUND_ONLY"
                reason_code = str(data.get("reason_code") or "").upper()
                if reason_code not in {
                    "BUYER_REMORSE", "QUALITY_ISSUE", "WRONG_ITEM", "LATE_DELIVERY", "MERCHANT_FAULT", "OTHER"
                }:
                    reason_code = "OTHER"
                add(
                    "propose_refund",
                    {"order_id": order_id, "refund_type": refund_type, "items": items, "reason_code": reason_code},
                    "退款需审批后由主管统一提案",
                )
        if any(word in text for word in ("补发", "重发")):
            raw_items = data.get("items") if isinstance(data.get("items"), list) else []
            items = []
            for item in raw_items:
                if isinstance(item, dict):
                    item_id = str(pick(item, "order_item_id", "item_id", "id", default="") or "")
                    if is_uuid_text(item_id):
                        qty = item.get("quantity") if isinstance(item.get("quantity"), int) else 1
                        items.append({"order_item_id": item_id, "quantity": max(1, int(qty))})
            if items:
                add(
                    "propose_reship",
                    {"order_id": order_id, "items": items, "reason": _reason_text(text, data, "订单异常补发")},
                    "补发需审批后由主管统一提案",
                )

    deduped: list[dict[str, Any]] = []
    seen: set[tuple[str, str]] = set()
    for action in actions:
        key = (action["tool_name"], action["args_hash"])
        if key in seen:
            continue
        seen.add(key)
        deduped.append(action)
    return deduped


def normalize_suggested_actions(actions: Any) -> list[Any]:
    if not isinstance(actions, list):
        return []
    normalized: list[Any] = []
    for item in actions[:10]:
        if isinstance(item, str):
            normalized.append(item[:500])
        elif isinstance(item, dict):
            try:
                normalized.append(json.loads(json.dumps(item, ensure_ascii=False, default=str)))
            except (TypeError, ValueError):
                continue
    return normalized


__all__ = ["action_domain", "extract_goal_actions", "normalize_suggested_actions"]
