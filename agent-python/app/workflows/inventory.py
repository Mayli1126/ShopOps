"""Inventory operations workflow (T24): stock/trend/forecast reads, purchase/adjustment approval proposals."""
from __future__ import annotations

import re
from typing import Any

from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.models.entities import AgentRun
from app.workflows.domain_base import (
    BusinessWorkflow,
    collect_uuid_values,
    extract_int,
    extract_iso_datetime,
    extract_json_payload,
    extract_labeled_text,
    extract_labeled_uuid,
    extract_list,
    extract_time_range,
    first_uuid_text,
    is_uuid_text,
    kv_text,
    pick,
    recursive_get,
)


class InventoryWorkflow(BusinessWorkflow):
    workflow_name = "inventory_ops"
    skill_id = "inventory_ops"
    state_key = "inventory_workflow"
    domain = "INVENTORY"

    async def execute_new(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        goal = run.goal or ""
        lowered = goal.lower()
        entities = state.get("entities") or {}
        payload = extract_json_payload(goal) or {}
        sku_id = (
            str(payload.get("sku_id") or "")
            or str(entities.get("sku_id") or "")
            or extract_labeled_uuid(goal, (r"sku\s*(?:ID|id|编号)?", r"规格\s*(?:ID|id|编号)?"))
        )
        if not state.get("allowed_tools"):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="当前角色没有库存运营 Skill 权限，未执行任何读写操作。",
                error_code=ErrorCode.FORBIDDEN.value,
            )
            return
        has_quantity = extract_int(goal, (r"数量", r"quantity", r"qty", r"采购数量", r"补货数量")) is not None
        wants_purchase = any(
            word in lowered
            for word in ("采购单", "采购提案", "提交采购", "创建采购", "采购订单", "补货采购", "propose_purchase_order")
        ) or (
            ("采购" in goal or "补货" in goal)
            and (has_quantity or "供应商" in goal or "supplier" in lowered)
            and not any(word in goal for word in ("建议", "分析", "预测"))
        )
        wants_adjust = any(
            word in lowered
            for word in ("库存调整", "调整库存", "盘点修正", "库存修正", "adjust_inventory", "库存增减")
        ) or ("调整" in goal and "库存" in goal)
        is_trend = any(word in lowered for word in ("销量趋势", "销售趋势", "sales_trend", "trend"))
        is_forecast = any(word in lowered for word in ("库存预测", "补货预测", "forecast", "预测"))
        is_purchase_list = any(
            word in lowered for word in ("采购单列表", "查询采购单", "采购订单列表", "list_purchase_orders")
        )
        is_low_stock = any(
            word in lowered for word in ("低库存", "库存预警", "补货建议", "补货分析", "预警")
        )
        is_inventory_list = any(word in lowered for word in ("库存列表", "查询库存", "库存清单", "get_inventory"))
        needs_sku_entity = wants_adjust or wants_purchase or is_trend or is_forecast or (
            not is_purchase_list and not (is_low_stock and not sku_id) and not is_inventory_list
        )
        if not sku_id and needs_sku_entity and not entities.get("product_id"):
            blocked = collect_uuid_values(payload, exclude_keys=("sku_id",))
            for key in (
                "product_id", "campaign_id", "activity_id", "coupon_id", "order_id",
                "anomaly_id", "batch_id", "finding_id",
            ):
                value = entities.get(key)
                if isinstance(value, str) and is_uuid_text(value):
                    blocked.add(value.lower())
            candidate = first_uuid_text(goal, exclude=blocked)
            if candidate:
                sku_id = candidate
                entities["sku_id"] = candidate
        if wants_adjust:
            await self._adjust_inventory(session, run, state, goal, payload, sku_id)
            return
        if wants_purchase:
            await self._propose_purchase(session, run, state, goal, payload, sku_id)
            return
        if is_trend:
            await self._sales_trend(session, run, state, goal, payload, sku_id)
            return
        if is_forecast:
            await self._forecast(session, run, state, goal, payload, sku_id)
            return
        if is_purchase_list:
            await self._list_purchase_orders(session, run, state, goal, payload)
            return
        if is_low_stock and not sku_id:
            await self._low_stock(session, run, state, goal, payload)
            return
        if sku_id:
            await self._sku_analysis(session, run, state, goal, payload, sku_id)
            return
        if is_inventory_list:
            await self._list_inventory(session, run, state, goal, payload)
            return
        await self._finish_clarification(
            session,
            run,
            state,
            "请提供 SKU ID 或明确库存操作（查询库存、低库存分析、销量趋势、库存预测、采购单或库存调整）。",
        )

    # ------------------------------------------------------------ writes
    async def _propose_purchase(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], sku_id: str
    ) -> None:
        if not sku_id or not is_uuid_text(sku_id):
            await self._finish_clarification(session, run, state, "请提供要采购/补货的 SKU ID（UUID）。")
            return
        quantity = payload.get("quantity")
        if not isinstance(quantity, int):
            quantity = extract_int(goal, (r"采购数量", r"补货数量", r"数量", r"quantity", r"qty"))
        supplier = payload.get("supplier") or extract_labeled_text(goal, (r"供应商", r"supplier"))
        expected_at = payload.get("expected_at") if isinstance(payload.get("expected_at"), str) else None
        if not expected_at:
            expected_at = extract_iso_datetime(
                goal, (r"预计到货", r"到货时间", r"到货日期", r"交期", r"expected_at", r"expectedAt")
            )
        if not expected_at:
            from app.workflows.domain_base import normalize_datetime_token

            match = re.search(r"20\d{2}-\d{2}-\d{2}(?:[T ]\d{2}:\d{2}(?::\d{2})?(?:Z|[+-]\d{2}:?\d{2})?)?", goal)
            if match:
                expected_at = normalize_datetime_token(match.group(0))
        missing = []
        if quantity is None or quantity <= 0:
            missing.append("数量(quantity)")
        if not supplier:
            missing.append("供应商(supplier)")
        if not expected_at:
            missing.append("预计到货时间(expected_at)")
        if missing:
            await self._finish_clarification(
                session, run, state, "提交采购提案前请补充：" + "、".join(missing) + "。未提交任何采购提案。"
            )
            return
        args = {
            "sku_id": sku_id,
            "quantity": int(quantity),
            "supplier": str(supplier),
            "expected_at": expected_at,
        }
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_purchase", facts={"action": "propose_purchase_order", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"purchase:{sku_id}:{quantity}:{supplier}:{expected_at}",
            tool_name="propose_purchase_order",
            args=args,
            stage="WAITING_PURCHASE_APPROVAL",
            verify={"action_kind": "purchase", "sku_id": sku_id, "quantity": int(quantity), "supplier": str(supplier)},
        )
        await self._verify_write_result(
            session, run, state,
            {
                "action_type": "CREATE_PURCHASE_ORDER",
                "args": args,
                "verify": {"action_kind": "purchase", "sku_id": sku_id, "quantity": int(quantity), "supplier": str(supplier)},
            },
            None,
            result.data,
        )

    async def _adjust_inventory(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], sku_id: str
    ) -> None:
        if not sku_id or not is_uuid_text(sku_id):
            await self._finish_clarification(session, run, state, "请提供要调整库存的 SKU ID（UUID）。")
            return
        delta = payload.get("delta")
        if not isinstance(delta, int):
            delta = extract_int(goal, (r"调整数量", r"调整库存", r"库存调整", r"delta", r"增减数量", r"变动数量"))
        if delta is None:
            match = re.search(r"(?:库存|数量|调整)\s*(?:数量)?\s*[:：=]?\s*([+-]\d+)", goal)
            if match:
                delta = int(match.group(1))
        if delta is None:
            decrease = extract_int(goal, (r"减少", r"扣减"))
            increase = extract_int(goal, (r"增加", r"补入"))
            if decrease is not None:
                delta = -abs(int(decrease))
            elif increase is not None:
                delta = abs(int(increase))
        reason = payload.get("reason") or extract_labeled_text(goal, (r"原因", r"reason"))
        if delta is None or int(delta) == 0:
            await self._finish_clarification(session, run, state, "请提供非零的库存调整数量（delta，可为负数）。")
            return
        if not reason:
            await self._finish_clarification(session, run, state, "请提供库存调整原因（reason）。未提交任何调整提案。")
            return
        args: dict[str, Any] = {"sku_id": sku_id, "delta": int(delta), "reason": str(reason)}
        expected_version = payload.get("expected_inventory_version")
        if not isinstance(expected_version, int):
            expected_version = extract_int(goal, (r"expected_inventory_version", r"库存版本"))
        if expected_version is not None:
            args["expected_inventory_version"] = expected_version
        before_result = await self._invoke_tool(
            session, run, state,
            logical_id=f"read_inventory_before_adjust:{sku_id}",
            tool_name="get_inventory",
            args={"sku_id": sku_id},
        )
        if before_result.status != "OK" or not isinstance(before_result.data, dict):
            await self._finish_tool_failure(session, run, state, result=before_result, what="库存")
            return
        before = self._inventory_snapshot(before_result.data)
        analysis = await self._model_analyze(
            session,
            run,
            state,
            purpose="inventory_adjustment",
            facts={"action": "propose_inventory_adjustment", "args": args, "before": before},
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "adjustment", "sku_id": sku_id, "delta": int(delta), "before": before}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"adjust:{sku_id}:{delta}:{reason}",
            tool_name="propose_inventory_adjustment",
            args=args,
            stage="WAITING_ADJUSTMENT_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "ADJUST_INVENTORY", "args": args, "verify": verify},
            None,
            result.data,
        )

    # ------------------------------------------------------------- reads
    async def _low_stock(self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]) -> None:
        args: dict[str, Any] = {}
        threshold = payload.get("threshold")
        if not isinstance(threshold, int):
            threshold = extract_int(goal, (r"阈值", r"低库存阈值", r"threshold"))
        if threshold is not None:
            args["threshold"] = threshold
        result = await self._invoke_tool(
            session, run, state, logical_id="list_low_stock_products", tool_name="list_low_stock_products", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="低库存商品")
            return
        items = extract_list(result.data, ("items", "products", "list", "records"))
        if not items:
            content = "未查询到低库存商品数据，当前无法给出补货建议（不编造库存或销量数值）。"
            outcome = "INSUFFICIENT_DATA"
        else:
            lines = []
            for item in items[:10]:
                if isinstance(item, dict):
                    lines.append(
                        kv_text(
                            [
                                ("SKU", pick(item, "sku_id", "id", "sku")),
                                ("商品", pick(item, "product_id", "title", "name")),
                                ("可用库存", pick(item, "available", "available_stock", "stock", "on_hand")),
                                ("阈值", pick(item, "threshold", "safety_stock", "low_stock_threshold")),
                            ]
                        )
                    )
            content = f"共查询到 {len(items)} 条低库存数据。\n" + "\n".join(lines)
            outcome = "LOW_STOCK_ANALYSIS"
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_low_stock", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="list_low_stock_products"
        )

    async def _list_inventory(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args = {}
        for key in ("page", "page_size"):
            value = payload.get(key)
            if not isinstance(value, int):
                value = extract_int(goal, (key, "页码" if key == "page" else "每页数量"))
            if isinstance(value, int):
                args[key] = value
        result = await self._invoke_tool(
            session, run, state, logical_id="get_inventory:list", tool_name="get_inventory", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="库存列表")
            return
        items = extract_list(result.data, ("items", "inventory", "list", "records"))
        if not items:
            content = "未查询到库存记录，无法展示库存明细。"
            outcome = "INSUFFICIENT_DATA"
        else:
            lines = []
            for item in items[:10]:
                if isinstance(item, dict):
                    lines.append(
                        kv_text(
                            [
                                ("SKU", pick(item, "sku_id", "id")),
                                ("现有库存", pick(item, "on_hand", "onHand", "stock")),
                                ("可用库存", pick(item, "available", "available_stock")),
                                ("预留", pick(item, "reserved")),
                                ("锁定", pick(item, "locked")),
                            ]
                        )
                    )
            content = f"库存列表共 {len(items)} 条。\n" + "\n".join(lines)
            outcome = "INVENTORY_LIST"
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_list", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(session, run, state, outcome=outcome, content=content, action="get_inventory")

    async def _list_purchase_orders(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args: dict[str, Any] = {}
        status = payload.get("status") or extract_labeled_text(goal, (r"状态", r"status"))
        if isinstance(status, str) and status.upper() in {
            "ORDERED", "PARTIALLY_RECEIVED", "RECEIVED", "CANCELLED"
        }:
            args["status"] = status.upper()
        result = await self._invoke_tool(
            session, run, state, logical_id="list_purchase_orders", tool_name="list_purchase_orders", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="采购单列表")
            return
        items = extract_list(result.data, ("orders", "items", "purchase_orders", "list", "records"))
        if not items:
            content = "未查询到采购单记录。"
            outcome = "INSUFFICIENT_DATA"
        else:
            lines = []
            for item in items[:10]:
                if isinstance(item, dict):
                    lines.append(
                        kv_text(
                            [
                                ("采购单", pick(item, "id", "order_id", "purchase_order_id")),
                                ("SKU", pick(item, "sku_id", "sku")),
                                ("数量", pick(item, "quantity")),
                                ("供应商", pick(item, "supplier")),
                                ("状态", pick(item, "status")),
                                ("预计到货", pick(item, "expected_at", "expectedAt")),
                            ]
                        )
                    )
            content = f"采购单列表共 {len(items)} 条。\n" + "\n".join(lines)
            outcome = "PURCHASE_ORDER_LIST"
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_purchase_orders", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="list_purchase_orders"
        )

    async def _sales_trend(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], sku_id: str
    ) -> None:
        if not sku_id or not is_uuid_text(sku_id):
            await self._finish_clarification(session, run, state, "请提供要查询销量趋势的 SKU ID（UUID）。")
            return
        args: dict[str, Any] = {"sku_id": sku_id}
        days = payload.get("days")
        if not isinstance(days, int):
            days = extract_int(goal, (r"days", r"天数"))
        if not isinstance(days, int):
            match_days = re.search(r"(?:近|最近|last)\s*(\d+)\s*天", goal, re.I)
            if match_days:
                days = int(match_days.group(1))
        if days is not None:
            args["days"] = int(days)
        start, end = extract_time_range(goal)
        if isinstance(payload.get("from"), str):
            start = payload["from"]
        if isinstance(payload.get("to"), str):
            end = payload["to"]
        if start and end:
            args["from"], args["to"] = start, end
        result = await self._invoke_tool(
            session, run, state, logical_id=f"sales_trend:{sku_id}", tool_name="get_sales_trend", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="销量趋势")
            return
        data = result.data
        points = extract_list(data, ("points", "trend", "series", "items", "records"))
        if not points and all(
            recursive_get(data, (key,), default=None) is None
            for key in ("total_sales", "total_quantity", "sales", "quantity", "avg_daily", "days")
        ):
            content = "销量趋势接口未返回足够数据，无法得出趋势结论，未编造销量数据。"
            outcome = "INSUFFICIENT_DATA"
        else:
            content = "销量趋势数据：" + kv_text(
                [
                    ("SKU", sku_id),
                    ("统计区间", f"{start or '-'} ~ {end or '-'}" if (start or end) else None),
                    ("天数", args.get("days")),
                    ("数据点", len(points) if points else None),
                    ("汇总", pick(data, "summary", "total_sales", "total_quantity", "quantity")),
                ]
            )
            outcome = "SALES_TREND"
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_sales_trend", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="get_sales_trend"
        )

    async def _forecast(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], sku_id: str
    ) -> None:
        if not sku_id or not is_uuid_text(sku_id):
            await self._finish_clarification(session, run, state, "请提供要预测库存的 SKU ID（UUID）。")
            return
        args: dict[str, Any] = {"sku_id": sku_id}
        for key, labels in {
            "safety_stock": (r"safety_stock", r"安全库存"),
            "lead_time_days": (r"lead_time_days", r"备货天数", r"交期天数"),
            "safety_cover_days": (r"safety_cover_days", r"覆盖天数"),
        }.items():
            value = payload.get(key)
            if not isinstance(value, int):
                value = extract_int(goal, labels)
            if value is not None:
                args[key] = int(value)
        result = await self._invoke_tool(
            session, run, state, logical_id=f"inventory_forecast:{sku_id}", tool_name="get_inventory_forecast", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="库存预测")
            return
        data = result.data
        forecast_value = recursive_get(
            data, ("suggested_purchase_quantity", "recommended_quantity", "forecast", "daily_sales", "available", "quantity")
        )
        if forecast_value is None and not extract_list(data, ("items", "series", "points")):
            content = "库存预测接口未返回足够数据，无法给出可靠补货数量，未编造预测值。"
            outcome = "INSUFFICIENT_DATA"
        else:
            content = "库存预测数据：" + kv_text(
                [
                    ("SKU", sku_id),
                    ("当前可用", recursive_get(data, ("available", "on_hand", "current_stock"))),
                    ("预测日均销量", recursive_get(data, ("daily_sales", "avg_daily_sales", "forecast_daily_sales"))),
                    ("建议采购量", recursive_get(data, ("suggested_purchase_quantity", "recommended_quantity", "reorder_quantity"))),
                    ("缺货风险", recursive_get(data, ("stockout_risk", "risk_level", "days_of_cover"))),
                ]
            )
            outcome = "INVENTORY_FORECAST"
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_forecast", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="get_inventory_forecast"
        )

    async def _sku_analysis(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], sku_id: str
    ) -> None:
        if not is_uuid_text(sku_id):
            await self._finish_clarification(session, run, state, "SKU ID 格式不正确，请提供有效 UUID。")
            return
        inv_result = await self._invoke_tool(
            session, run, state,
            logical_id=f"get_inventory:{sku_id}",
            tool_name="get_inventory",
            args={"sku_id": sku_id},
        )
        if inv_result.status != "OK" or not isinstance(inv_result.data, dict):
            await self._finish_tool_failure(session, run, state, result=inv_result, what="库存")
            return
        facts: dict[str, Any] = {"inventory": inv_result.data}
        content_parts = [
            "库存信息："
            + kv_text(
                [
                    ("SKU", sku_id),
                    ("现有库存", recursive_get(inv_result.data, ("on_hand", "onHand", "stock", "quantity"))),
                    ("可用库存", recursive_get(inv_result.data, ("available", "available_stock"))),
                    ("预留", recursive_get(inv_result.data, ("reserved",))),
                    ("锁定", recursive_get(inv_result.data, ("locked",))),
                ]
            )
        ]
        wants_advice = any(word in goal for word in ("补货", "建议", "预测", "趋势", "分析"))
        if wants_advice or any(word in goal for word in ("预测", "forecast")):
            forecast_result = await self._invoke_tool(
                session, run, state,
                logical_id=f"inventory_forecast:{sku_id}",
                tool_name="get_inventory_forecast",
                args={"sku_id": sku_id},
            )
            if forecast_result.status == "OK" and isinstance(forecast_result.data, dict):
                facts["forecast"] = forecast_result.data
                content_parts.append(
                    "预测信息："
                    + kv_text(
                        [
                            ("建议采购量", recursive_get(forecast_result.data, ("suggested_purchase_quantity", "recommended_quantity", "reorder_quantity"))),
                            ("预测日均销量", recursive_get(forecast_result.data, ("daily_sales", "avg_daily_sales"))),
                            ("缺货风险", recursive_get(forecast_result.data, ("stockout_risk", "risk_level"))),
                        ]
                    )
                )
            elif forecast_result.status != "OK":
                content_parts.append(f"库存预测查询失败（{forecast_result.error_code or 'TOOL_FAILED'}），不编造预测结果。")
        if wants_advice and any(word in goal for word in ("趋势", "分析")):
            days = extract_int(goal, (r"天数", r"days"))
            trend_args: dict[str, Any] = {"sku_id": sku_id}
            if days is not None:
                trend_args["days"] = days
            trend_result = await self._invoke_tool(
                session, run, state,
                logical_id=f"sales_trend:{sku_id}",
                tool_name="get_sales_trend",
                args=trend_args,
            )
            if trend_result.status == "OK" and isinstance(trend_result.data, dict):
                facts["sales_trend"] = trend_result.data
                points = extract_list(trend_result.data, ("points", "trend", "series", "items", "records"))
                content_parts.append(
                    "销量趋势："
                    + kv_text(
                        [
                            ("数据点", len(points) if points else None),
                            ("汇总", pick(trend_result.data, "summary", "total_sales", "total_quantity")),
                        ]
                    )
                    + ("（接口未返回足够趋势数据）" if not points and not pick(trend_result.data, "summary", "total_sales", "total_quantity") else "")
                )
            elif trend_result.status != "OK":
                content_parts.append(f"销量趋势查询失败（{trend_result.error_code or 'TOOL_FAILED'}），不编造销量数据。")
        analysis = await self._model_analyze(
            session, run, state, purpose="inventory_sku_analysis", facts=facts
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome="INVENTORY_ANALYSIS", content="\n".join(content_parts), action="get_inventory"
        )

    # ------------------------------------------------------------- verify
    @staticmethod
    def _inventory_snapshot(data: dict[str, Any]) -> dict[str, Any]:
        return {
            "on_hand": pick(data, "on_hand", "onHand", "stock", "quantity"),
            "available": pick(data, "available", "available_stock"),
            "reserved": pick(data, "reserved"),
            "locked": pick(data, "locked"),
        }

    async def verify_after_resume(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        pending: dict[str, Any],
        event: dict[str, Any],
    ) -> None:
        await self._verify_write_result(session, run, state, pending, event, None)

    async def _verify_write_result(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        pending: dict[str, Any],
        event: dict[str, Any] | None,
        direct_data: Any,
    ) -> None:
        verify = pending.get("verify") if isinstance(pending.get("verify"), dict) else {}
        kind = str(verify.get("action_kind") or "purchase")
        args = pending.get("args") if isinstance(pending.get("args"), dict) else {}
        sku_id = str(verify.get("sku_id") or args.get("sku_id") or pick(state.get("entities") or {}, "sku_id") or "")
        action_type = str(pending.get("action_type") or kind)
        event_type = event.get("event_type") if isinstance(event, dict) else None
        if kind == "adjustment":
            if not sku_id or not is_uuid_text(sku_id):
                await self._finish_success(
                    session, run, state,
                    outcome="ADJUSTMENT_UNVERIFIED",
                    content="库存调整审批已有结果，但缺少 SKU 标识，无法读取库存验证，请以库存记录为准。",
                    action=action_type,
                    verification={"verified": False, "sku_id": None},
                )
                return
            result = await self._invoke_tool(
                session, run, state,
                logical_id=f"verify_inventory:{sku_id}:{pending.get('approval_id') or action_type}",
                tool_name="get_inventory",
                args={"sku_id": sku_id},
            )
            if result.status != "OK" or not isinstance(result.data, dict):
                await self._finish_tool_failure(session, run, state, result=result, what="库存状态")
                return
            after = self._inventory_snapshot(result.data)
            before = verify.get("before") if isinstance(verify.get("before"), dict) else {}
            delta = verify.get("delta")
            if not isinstance(delta, int):
                delta = args.get("delta")
            verified = False
            evidence: dict[str, Any] = {"sku_id": sku_id, "before": before, "after": after, "delta": delta, "event_type": event_type}
            if isinstance(delta, int):
                for field in ("on_hand", "available"):
                    prior = before.get(field)
                    current = after.get(field)
                    if isinstance(prior, (int, float)) and isinstance(current, (int, float)):
                        if int(current) == int(prior) + int(delta):
                            verified = True
                            evidence["verified_field"] = field
                            evidence["expected"] = int(prior) + int(delta)
                            evidence["observed"] = int(current)
                            break
            verification = {"verified": verified, **evidence}
            self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
            state.setdefault(self.state_key, {})["last_verification"] = verification
            state.setdefault(self.state_key, {})["stage"] = "RESUME_DONE"
            if verified:
                content = "库存调整已通过重新读取库存数量验证。"
                outcome = "ADJUSTMENT_VERIFIED"
            else:
                content = "库存调整审批动作已有结果，但未能通过库存数量对比验证变更，请以库存记录为准。"
                outcome = "ADJUSTMENT_UNVERIFIED"
            await self._finish_success(
                session, run, state, outcome=outcome, content=content, action=action_type, verification=verification
            )
            return

        # Purchase order verification: read purchase order list and match sku + quantity + supplier.
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"verify_purchase:{sku_id}:{pending.get('approval_id') or action_type}",
            tool_name="list_purchase_orders",
            args={},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="采购单")
            return
        orders = extract_list(result.data, ("orders", "items", "purchase_orders", "list", "records"))
        quantity = verify.get("quantity") or args.get("quantity")
        supplier = verify.get("supplier") or args.get("supplier")
        matched: dict[str, Any] | None = None
        for order in orders:
            if not isinstance(order, dict):
                continue
            order_sku = str(recursive_get(order, ("sku_id", "sku"), default="") or "")
            order_status = str(recursive_get(order, ("status",), default="") or "").upper()
            if sku_id and order_sku and order_sku != sku_id:
                continue
            if order_status == "CANCELLED":
                continue
            if quantity is not None:
                order_qty = recursive_get(order, ("quantity",))
                if order_qty is not None and int(order_qty) != int(quantity):
                    continue
            if supplier and recursive_get(order, ("supplier",)) not in (None, "", supplier):
                continue
            matched = order
            break
        verified = matched is not None
        verification = {
            "verified": verified,
            "sku_id": sku_id,
            "quantity": quantity,
            "supplier": supplier,
            "purchase_order": redact_order(matched) if matched else None,
            "observed_count": len(orders),
            "event_type": event_type,
        }
        self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
        state.setdefault(self.state_key, {})["last_verification"] = verification
        state.setdefault(self.state_key, {})["stage"] = "RESUME_DONE"
        if verified:
            content = "采购单审批动作已执行，并已通过读取采购单列表验证。"
            outcome = "PURCHASE_VERIFIED"
        else:
            content = "采购审批流程已有结果，但尚未在采购单列表中匹配到对应采购单，请以采购单记录为准。"
            outcome = "PURCHASE_UNVERIFIED"
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action=action_type, verification=verification
        )


def redact_order(order: dict[str, Any] | None) -> dict[str, Any] | None:
    if not isinstance(order, dict):
        return None
    return {
        "id": pick(order, "id", "order_id", "purchase_order_id"),
        "sku_id": pick(order, "sku_id", "sku"),
        "quantity": pick(order, "quantity"),
        "supplier": pick(order, "supplier"),
        "status": pick(order, "status"),
    }


__all__ = ["InventoryWorkflow"]
