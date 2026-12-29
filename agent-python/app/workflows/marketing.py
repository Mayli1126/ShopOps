"""Marketing operations workflow (T24): flash-sale/coupon reads, draft plans, approvals, confirmations."""
from __future__ import annotations

import json
import re
from typing import Any

from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.models.entities import AgentRun
from app.workflows.domain_base import (
    BusinessWorkflow,
    collect_uuid_values,
    extract_datetime_tokens,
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


def _yuan_to_cents(value: str) -> int:
    return int(round(float(value) * 100))


class MarketingWorkflow(BusinessWorkflow):
    workflow_name = "marketing_ops"
    skill_id = "marketing_ops"
    state_key = "marketing_workflow"
    domain = "MARKETING"

    def _ids(self, goal: str, payload: dict[str, Any], state: dict[str, Any]) -> tuple[str, str]:
        entities = state.get("entities") or {}
        activity_id = (
            str(payload.get("activity_id") or "")
            or str(entities.get("activity_id") or "")
            or extract_labeled_uuid(
                goal,
                (r"秒杀\s*(?:活动)?\s*(?:ID|id|编号)?", r"活动\s*(?:ID|id|编号)?", r"flash[_\s-]?sale[_\s-]?id", r"activity[_\s-]?id"),
            )
        )
        coupon_id = (
            str(payload.get("coupon_id") or "")
            or str(entities.get("coupon_id") or "")
            or extract_labeled_uuid(goal, (r"优惠券\s*(?:ID|id|编号)?", r"券\s*(?:ID|id|编号)?", r"coupon[_\s-]?id"))
        )
        if not activity_id and not coupon_id:
            assigned = {
                str(value).lower()
                for key, value in entities.items()
                if key != "uuids" and isinstance(value, str) and is_uuid_text(value)
            }
            blocked = assigned | collect_uuid_values(payload, exclude_keys=("activity_id", "coupon_id"))
            uuids = [
                str(item).lower()
                for item in (entities.get("uuids") or [])
                if is_uuid_text(item) and str(item).lower() not in blocked
            ]
            lowered = goal.lower()
            if len(uuids) == 1:
                if "优惠券" in goal or "券" in goal or "coupon" in lowered:
                    coupon_id = uuids[0]
                elif "秒杀" in lowered or "活动" in goal or "flash sale" in lowered:
                    activity_id = uuids[0]
        return activity_id, coupon_id

    @staticmethod
    def _required_from_payload(payload: dict[str, Any], keys: tuple[str, ...]) -> dict[str, Any]:
        source = payload.get("plan") if isinstance(payload.get("plan"), dict) else payload
        return {key: source[key] for key in keys if key in source and source[key] is not None}

    async def execute_new(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        goal = run.goal or ""
        lowered = goal.lower()
        payload = extract_json_payload(goal) or {}
        activity_id, coupon_id = self._ids(goal, payload, state)
        is_coupon = bool(coupon_id) or any(word in goal for word in ("优惠券", "发券")) or "coupon" in lowered
        is_flash = bool(activity_id) or any(word in lowered for word in ("秒杀", "flash sale"))
        if not state.get("allowed_tools"):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="当前角色没有营销运营 Skill 权限，未执行任何读写操作。",
                error_code=ErrorCode.FORBIDDEN.value,
            )
            return
        if any(word in lowered for word in ("风险", "risk", "check_promotion_risk")):
            await self._check_risk(session, run, state, goal, payload, activity_id, coupon_id)
            return
        if any(word in lowered for word in ("候选", "选品", "list_flash_sale_candidates")):
            await self._flash_candidates(session, run, state, goal, payload)
            return
        if any(word in lowered for word in ("创建", "新建")) and (
            "create_flash_sale_plan" in lowered
            or ("秒杀" in goal and any(word in goal for word in ("计划", "方案", "活动")))
        ):
            await self._create_flash_plan(session, run, state, goal, payload)
            return
        if any(word in lowered for word in ("创建", "新建")) and (
            "create_coupon_plan" in lowered
            or ("优惠券" in goal and any(word in goal for word in ("计划", "方案", "券")))
        ):
            await self._create_coupon_plan(session, run, state, goal, payload)
            return
        if is_flash and (
            any(word in lowered for word in ("增加库存", "加库存", "补库存", "库存增加", "stock_increase", "库存量"))
            or ("增加" in goal and "库存" in goal)
        ):
            await self._flash_stock_increase(session, run, state, goal, payload, activity_id)
            return
        if is_coupon and (
            any(word in lowered for word in ("增加数量", "增加发放", "加量", "增加库存", "quantity_increase", "增加券", "发放数量"))
            or ("增加" in goal and any(word in goal for word in ("发放", "数量", "库存")))
        ):
            await self._coupon_quantity_increase(session, run, state, goal, payload, coupon_id)
            return
        if is_coupon:
            if any(word in lowered for word in ("暂停", "pause")):
                await self._coupon_confirm(session, run, state, goal, payload, coupon_id, action="pause")
                return
            if any(word in lowered for word in ("恢复", "resume")):
                await self._coupon_confirm(session, run, state, goal, payload, coupon_id, action="resume")
                return
            if any(word in lowered for word in ("结束", "终止", "end")):
                await self._coupon_confirm(session, run, state, goal, payload, coupon_id, action="end")
                return
            if any(word in lowered for word in ("发布", "publish")):
                await self._coupon_publish(session, run, state, goal, payload, coupon_id)
                return
            if any(word in lowered for word in ("表现", "数据", "分析", "performance")):
                await self._coupon_performance(session, run, state, goal, payload, coupon_id)
                return
        if is_flash:
            if any(word in lowered for word in ("暂停", "pause")):
                await self._flash_confirm(session, run, state, goal, payload, activity_id, action="pause")
                return
            if any(word in lowered for word in ("恢复", "resume")):
                await self._flash_confirm(session, run, state, goal, payload, activity_id, action="resume")
                return
            if any(word in lowered for word in ("结束", "终止", "end")):
                await self._flash_confirm(session, run, state, goal, payload, activity_id, action="end")
                return
            if any(word in lowered for word in ("发布", "publish")):
                await self._flash_publish(session, run, state, goal, payload, activity_id)
                return
            if any(word in lowered for word in ("表现", "数据", "分析", "performance")):
                await self._flash_performance(session, run, state, goal, payload, activity_id)
                return
        if any(word in lowered for word in ("发布活动", "活动发布")) and activity_id:
            await self._flash_publish(session, run, state, goal, payload, activity_id)
            return
        await self._finish_clarification(
            session,
            run,
            state,
            "请明确营销操作：秒杀候选/表现/创建计划/发布/增加库存/暂停/恢复/结束，或优惠券表现/创建计划/发布/增加数量/暂停/恢复/结束/风险检查。",
        )

    # ------------------------------------------------------------ parse plans
    def _flash_plan_args(self, goal: str, payload: dict[str, Any]) -> tuple[dict[str, Any] | None, list[str]]:
        allowed = ("name", "start_at", "end_at", "items")
        args = self._required_from_payload(payload, allowed)
        name = args.get("name") or extract_labeled_text(goal, (r"活动名称", r"名称", r"name")) or "秒杀活动"
        args["name"] = str(name)
        start = args.get("start_at") or extract_iso_datetime(goal, (r"活动开始", r"开始时间", r"start_at"))
        end = args.get("end_at") or extract_iso_datetime(goal, (r"活动结束", r"结束时间", r"end_at"))
        if not start or not end:
            parsed_start, parsed_end = extract_time_range(goal)
            start = start or parsed_start
            end = end or parsed_end
        if start:
            args["start_at"] = start
        if end:
            args["end_at"] = end
        items = args.get("items")
        if not isinstance(items, list) and isinstance(payload.get("items"), list):
            items = payload["items"]
        if not isinstance(items, list):
            match = re.search(r"items\s*[:=]\s*(\[[^\n]*?\])\s*(?:$|[，,;；])", goal, re.S)
            if match:
                try:
                    parsed = json.loads(match.group(1))
                    if isinstance(parsed, list):
                        items = parsed
                except (json.JSONDecodeError, ValueError):
                    items = None
        if not isinstance(items, list):
            sku_id = str(payload.get("sku_id") or "") or extract_labeled_uuid(
                goal, (r"sku\s*(?:ID|id|编号)?", r"规格\s*(?:ID|id|编号)?")
            )
            sale_price = payload.get("sale_price_cents")
            if not isinstance(sale_price, int):
                sale_price = extract_int(goal, (r"sale_price_cents", r"秒杀价（分）", r"活动价（分）"))
            if sale_price is None:
                match = re.search(r"(?:秒杀价|活动价)\s*(?:为|是|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", goal)
                if match:
                    sale_price = _yuan_to_cents(match.group(1))
                else:
                    sale_price = extract_int(goal, (r"秒杀价", r"活动价"))
            stock = payload.get("activity_stock")
            if not isinstance(stock, int):
                stock = extract_int(goal, (r"活动库存", r"activity_stock", r"库存"))
            limit = payload.get("per_user_limit")
            if not isinstance(limit, int):
                limit = extract_int(goal, (r"每人限购", r"限购", r"per_user_limit"))
            if sku_id and sale_price is not None and stock is not None and limit is not None:
                item: dict[str, Any] = {
                    "sku_id": sku_id,
                    "sale_price_cents": int(sale_price),
                    "activity_stock": int(stock),
                    "per_user_limit": int(limit),
                }
                if isinstance(payload.get("allow_coupon"), bool):
                    item["allow_coupon"] = payload["allow_coupon"]
                items = [item]
        if isinstance(items, list):
            args["items"] = items
        missing = []
        if not args.get("start_at"):
            missing.append("开始时间(start_at)")
        if not args.get("end_at"):
            missing.append("结束时间(end_at)")
        if not isinstance(args.get("items"), list) or not args["items"]:
            missing.append("活动商品(items)")
        return (args if not missing else None), missing

    def _coupon_plan_args(self, goal: str, payload: dict[str, Any]) -> tuple[dict[str, Any] | None, list[str]]:
        allowed = (
            "name", "coupon_type", "threshold_cents", "discount_amount_cents", "discount_rate_bps",
            "max_discount_cents", "scope_type", "scope_ids", "total_quantity", "per_user_limit",
            "claim_start_at", "claim_end_at", "use_start_at", "use_end_at",
        )
        args = self._required_from_payload(payload, allowed)
        args.setdefault("name", extract_labeled_text(goal, (r"活动名称", r"券名称", r"名称", r"name")) or "优惠券活动")
        if "coupon_type" not in args:
            if any(word in goal.lower() for word in ("折扣", "percent_off", "打折")):
                args["coupon_type"] = "PERCENT_OFF"
            else:
                args["coupon_type"] = "AMOUNT_OFF"
        if "threshold_cents" not in args:
            cents = extract_int(goal, (r"threshold_cents", r"门槛（分）", r"门槛\\(分\\)"))
            if cents is None:
                match = re.search(r"满\s*(\d+(?:\.\d+)?)\s*元", goal)
                if match:
                    cents = _yuan_to_cents(match.group(1))
                else:
                    cents = extract_int(goal, (r"门槛",))
            if cents is not None:
                args["threshold_cents"] = int(cents)
        if "discount_amount_cents" not in args and args.get("coupon_type") == "AMOUNT_OFF":
            cents = extract_int(goal, (r"discount_amount_cents", r"优惠金额（分）", r"减免（分）"))
            if cents is None:
                match = re.search(r"(?:立减|减|优惠)\s*(\d+(?:\.\d+)?)\s*元", goal)
                if match:
                    cents = _yuan_to_cents(match.group(1))
                else:
                    cents = extract_int(goal, (r"减免", r"优惠金额"))
            if cents is not None:
                args["discount_amount_cents"] = int(cents)
        if "discount_rate_bps" not in args and args.get("coupon_type") == "PERCENT_OFF":
            bps = extract_int(goal, (r"discount_rate_bps", r"折扣率"))
            if bps is None:
                match = re.search(r"(\d+(?:\.\d+)?)\s*折", goal)
                if match:
                    bps = int(round(float(match.group(1)) * 1000))
            if bps is not None:
                args["discount_rate_bps"] = int(bps)
        for key, labels in {
            "total_quantity": (r"total_quantity", r"发放数量", r"总数量", r"券数量"),
            "per_user_limit": (r"per_user_limit", r"每人限领", r"每人限购", r"限领"),
            "max_discount_cents": (r"max_discount_cents", r"最高优惠（分）"),
        }.items():
            if key not in args:
                value = extract_int(goal, labels)
                if value is not None:
                    args[key] = int(value)
        if "scope_type" not in args:
            if any(word in goal for word in ("指定商品", "商品列表", "PRODUCT_LIST")) or isinstance(payload.get("scope_ids"), list):
                args["scope_type"] = "PRODUCT_LIST"
            elif payload or any(word in goal for word in ("全场", "全部商品")):
                args["scope_type"] = "ALL_STORE_PRODUCTS"
        if "scope_ids" not in args and isinstance(payload.get("scope_ids"), list):
            args["scope_ids"] = payload["scope_ids"]
        for key, labels in {
            "claim_start_at": (r"领取开始", r"领券开始", r"claim_start_at"),
            "claim_end_at": (r"领取结束", r"领券结束", r"claim_end_at"),
            "use_start_at": (r"使用开始", r"使用起始", r"use_start_at"),
            "use_end_at": (r"使用结束", r"使用截止", r"use_end_at"),
        }.items():
            if key not in args:
                value = extract_iso_datetime(goal, labels)
                if value:
                    args[key] = value
        tokens = extract_datetime_tokens(goal)
        for key, index in (("claim_start_at", 0), ("claim_end_at", 1), ("use_start_at", 2), ("use_end_at", 3)):
            if key not in args and len(tokens) > index:
                args[key] = tokens[index]
        missing = []
        for key in ("name", "coupon_type", "threshold_cents", "total_quantity", "per_user_limit", "claim_start_at", "claim_end_at", "use_start_at", "use_end_at"):
            if args.get(key) is None:
                missing.append(key)
        if "discount_amount_cents" not in args and "discount_rate_bps" not in args:
            missing.append("discount_amount_cents 或 discount_rate_bps")
        return (args if not missing else None), missing

    # ------------------------------------------------------------- writes
    async def _create_flash_plan(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args, missing = self._flash_plan_args(goal, payload)
        if args is None:
            await self._finish_clarification(
                session, run, state, "创建秒杀活动草稿缺少字段：" + "、".join(missing) + "。未创建任何草稿。"
            )
            return
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_create_flash_plan", facts={"action": "create_flash_sale_plan", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"create_flash_plan:{args['name']}:{args['start_at']}:{args['end_at']}",
            tool_name="create_flash_sale_plan",
            args=args,
            stage="FLASH_PLAN_DRAFT",
        )
        await self._finish_success(
            session, run, state,
            outcome="FLASH_SALE_PLAN_DRAFT",
            content="已创建秒杀活动计划草稿（仅 DRAFT，未发布、未增加库存，后续发布/增加库存必须另行提交审批）。",
            action="create_flash_sale_plan",
            verification={"verified": True, "draft_only": True, "result": result.data},
        )

    async def _create_coupon_plan(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args, missing = self._coupon_plan_args(goal, payload)
        if args is None:
            await self._finish_clarification(
                session, run, state, "创建优惠券计划草稿缺少字段：" + "、".join(missing) + "。未创建任何草稿。"
            )
            return
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_create_coupon_plan", facts={"action": "create_coupon_plan", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"create_coupon_plan:{args['name']}:{args['claim_start_at']}:{args['claim_end_at']}",
            tool_name="create_coupon_plan",
            args=args,
            stage="COUPON_PLAN_DRAFT",
        )
        await self._finish_success(
            session, run, state,
            outcome="COUPON_PLAN_DRAFT",
            content="已创建优惠券计划草稿（仅 DRAFT，未发布、未增加数量，后续发布/增加数量必须另行提交审批）。",
            action="create_coupon_plan",
            verification={"verified": True, "draft_only": True, "result": result.data},
        )

    async def _flash_publish(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], activity_id: str
    ) -> None:
        if not activity_id or not is_uuid_text(activity_id):
            await self._finish_clarification(session, run, state, "请提供要发布的秒杀活动 ID（activity_id，UUID）。")
            return
        args: dict[str, Any] = {"activity_id": activity_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"活动版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_flash_publish", facts={"action": "propose_flash_sale_publish", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "flash_publish", "activity_id": activity_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"flash_publish:{activity_id}:{expected or '-'}",
            tool_name="propose_flash_sale_publish",
            args=args,
            stage="WAITING_FLASH_PUBLISH_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "PUBLISH_FLASH_SALE", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _flash_stock_increase(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], activity_id: str
    ) -> None:
        if not activity_id or not is_uuid_text(activity_id):
            await self._finish_clarification(session, run, state, "请提供要增加库存的秒杀活动 ID（activity_id，UUID）。")
            return
        items = payload.get("items")
        if not isinstance(items, list) or not items:
            if isinstance(payload.get("activity_item_id"), str) and isinstance(payload.get("delta"), int):
                items = [{"activity_item_id": payload["activity_item_id"], "delta": payload["delta"]}]
            else:
                item_id = str((state.get("entities") or {}).get("activity_item_id") or "") or extract_labeled_uuid(
                    goal, (r"活动商品\s*(?:ID|id|编号)?", r"activity_item_id")
                )
                delta = extract_int(goal, (r"增加库存", r"库存增量", r"delta", r"增加数量"))
                if item_id and delta is not None and delta > 0:
                    items = [{"activity_item_id": item_id, "delta": int(delta)}]
        if not isinstance(items, list) or not items:
            await self._finish_clarification(
                session, run, state, "增加秒杀库存需要活动商品 items（activity_item_id 与 delta）。未提交任何提案。"
            )
            return
        args: dict[str, Any] = {"activity_id": activity_id, "items": items}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"活动版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_flash_stock", facts={"action": "propose_flash_sale_stock_increase", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "flash_stock", "activity_id": activity_id, "items": items}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"flash_stock:{activity_id}:{json.dumps(items, sort_keys=True, ensure_ascii=False)}",
            tool_name="propose_flash_sale_stock_increase",
            args=args,
            stage="WAITING_FLASH_STOCK_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "INCREASE_FLASH_SALE_STOCK", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _coupon_publish(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], coupon_id: str
    ) -> None:
        if not coupon_id or not is_uuid_text(coupon_id):
            await self._finish_clarification(session, run, state, "请提供要发布的优惠券 ID（coupon_id，UUID）。")
            return
        args: dict[str, Any] = {"coupon_id": coupon_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"优惠券版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_coupon_publish", facts={"action": "propose_coupon_publish", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "coupon_publish", "coupon_id": coupon_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"coupon_publish:{coupon_id}:{expected or '-'}",
            tool_name="propose_coupon_publish",
            args=args,
            stage="WAITING_COUPON_PUBLISH_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "PUBLISH_COUPON", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _coupon_quantity_increase(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], coupon_id: str
    ) -> None:
        if not coupon_id or not is_uuid_text(coupon_id):
            await self._finish_clarification(session, run, state, "请提供要增加发放数量的优惠券 ID（coupon_id，UUID）。")
            return
        delta = payload.get("delta")
        if not isinstance(delta, int):
            delta = extract_int(goal, (r"增加数量", r"增加发放", r"delta", r"增量", r"数量"))
        if delta is None or delta <= 0:
            await self._finish_clarification(session, run, state, "请提供要增加的优惠券数量（delta，正整数）。")
            return
        args: dict[str, Any] = {"coupon_id": coupon_id, "delta": int(delta)}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"优惠券版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_coupon_quantity", facts={"action": "propose_coupon_quantity_increase", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": "coupon_quantity", "coupon_id": coupon_id, "delta": int(delta)}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"coupon_quantity:{coupon_id}:{delta}",
            tool_name="propose_coupon_quantity_increase",
            args=args,
            stage="WAITING_COUPON_QUANTITY_APPROVAL",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "INCREASE_COUPON_QUANTITY", "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _flash_confirm(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], activity_id: str, *, action: str
    ) -> None:
        tool_name = f"{action}_flash_sale"
        if not activity_id or not is_uuid_text(activity_id):
            await self._finish_clarification(session, run, state, f"请提供要{action}的秒杀活动 ID（activity_id，UUID）。")
            return
        args: dict[str, Any] = {"activity_id": activity_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"活动版本"))
        if expected is not None:
            args["expected_version"] = expected
        action_type = {"pause": "PAUSE_FLASH_SALE", "resume": "RESUME_FLASH_SALE", "end": "END_FLASH_SALE"}[action]
        analysis = await self._model_analyze(
            session, run, state, purpose=f"marketing_flash_{action}", facts={"action": action_type, "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": f"flash_{action}", "activity_id": activity_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"flash_{action}:{activity_id}:{expected or '-'}",
            tool_name=tool_name,
            args=args,
            stage=f"WAITING_FLASH_{action.upper()}_CONFIRMATION",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": action_type, "args": args, "verify": verify},
            None,
            result.data,
        )

    async def _coupon_confirm(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], coupon_id: str, *, action: str
    ) -> None:
        tool_name = f"{action}_coupon"
        if not coupon_id or not is_uuid_text(coupon_id):
            await self._finish_clarification(session, run, state, f"请提供要{action}的优惠券 ID（coupon_id，UUID）。")
            return
        args: dict[str, Any] = {"coupon_id": coupon_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"优惠券版本"))
        if expected is not None:
            args["expected_version"] = expected
        action_type = {"pause": "PAUSE_COUPON", "resume": "RESUME_COUPON", "end": "END_COUPON"}[action]
        analysis = await self._model_analyze(
            session, run, state, purpose=f"marketing_coupon_{action}", facts={"action": action_type, "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        verify = {"action_kind": f"coupon_{action}", "coupon_id": coupon_id}
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"coupon_{action}:{coupon_id}:{expected or '-'}",
            tool_name=tool_name,
            args=args,
            stage=f"WAITING_COUPON_{action.upper()}_CONFIRMATION",
            verify=verify,
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": action_type, "args": args, "verify": verify},
            None,
            result.data,
        )

    # ------------------------------------------------------------- reads
    async def _flash_candidates(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args: dict[str, Any] = {}
        for key in ("keyword", "category_id", "page", "page_size"):
            if payload.get(key) is not None:
                args[key] = payload[key]
        keyword = extract_labeled_text(goal, (r"关键词", r"keyword"))
        if keyword and "keyword" not in args:
            args["keyword"] = keyword
        result = await self._invoke_tool(
            session, run, state, logical_id="flash_sale_candidates", tool_name="list_flash_sale_candidates", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="秒杀候选商品")
            return
        items = extract_list(result.data, ("items", "candidates", "products", "list", "records"))
        if not items:
            content = "未查询到秒杀候选商品数据。"
            outcome = "INSUFFICIENT_DATA"
        else:
            lines = []
            for item in items[:10]:
                if isinstance(item, dict):
                    lines.append(
                        kv_text(
                            [
                                ("商品", pick(item, "product_id", "id", "title")),
                                ("SKU", pick(item, "sku_id", "sku")),
                                ("价格(分)", pick(item, "price_cents", "price")),
                                ("库存", pick(item, "available", "available_stock", "stock")),
                            ]
                        )
                    )
            content = f"秒杀候选商品共 {len(items)} 条。\n" + "\n".join(lines)
            outcome = "FLASH_SALE_CANDIDATES"
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_flash_candidates", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="list_flash_sale_candidates"
        )

    async def _flash_performance(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], activity_id: str
    ) -> None:
        if not activity_id or not is_uuid_text(activity_id):
            await self._finish_clarification(session, run, state, "请提供秒杀活动 ID（activity_id，UUID）。")
            return
        args: dict[str, Any] = {"activity_id": activity_id}
        start, end = extract_time_range(goal)
        if isinstance(payload.get("from"), str):
            start = payload["from"]
        if isinstance(payload.get("to"), str):
            end = payload["to"]
        if start and end:
            args["from"], args["to"] = start, end
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"flash_performance:{activity_id}:{start or '-'}:{end or '-'}",
            tool_name="get_flash_sale_performance",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="秒杀活动表现")
            return
        data = result.data
        status = recursive_get(data, ("status", "activity_status", "state"))
        metrics = {
            key: recursive_get(data, (key,))
            for key in ("orders", "order_count", "gmv_cents", "revenue_cents", "sold_quantity", "conversions", "remaining_stock", "activity_stock", "conversion_rate")
            if recursive_get(data, (key,)) is not None
        }
        if not metrics and status is None and not data:
            content = "秒杀活动表现接口未返回足够指标，样本不足，无法得出结论。"
            outcome = "INSUFFICIENT_DATA"
        else:
            content = "秒杀活动表现（引用工具数据）：" + kv_text(
                [("活动", activity_id), ("状态", status), ("统计区间", f"{start or '-'} ~ {end or '-'}" if (start or end) else None), *list(metrics.items())]
            )
            outcome = "FLASH_SALE_PERFORMANCE"
        citations = [{"source": "get_flash_sale_performance", "activity_id": activity_id, "from": start, "to": end, "data": metrics or {"status": status}}]
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_flash_performance", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="get_flash_sale_performance", citations=citations
        )

    async def _coupon_performance(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], coupon_id: str
    ) -> None:
        if not coupon_id or not is_uuid_text(coupon_id):
            await self._finish_clarification(session, run, state, "请提供优惠券 ID（coupon_id，UUID）。")
            return
        args: dict[str, Any] = {"coupon_id": coupon_id}
        start, end = extract_time_range(goal)
        if isinstance(payload.get("from"), str):
            start = payload["from"]
        if isinstance(payload.get("to"), str):
            end = payload["to"]
        if start and end:
            args["from"], args["to"] = start, end
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"coupon_performance:{coupon_id}:{start or '-'}:{end or '-'}",
            tool_name="analyze_coupon_performance",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="优惠券表现")
            return
        data = result.data
        status = recursive_get(data, ("status", "coupon_status", "state"))
        metrics = {
            key: recursive_get(data, (key,))
            for key in ("claimed", "claimed_count", "used", "used_count", "redeemed", "gmv_cents", "discount_cents", "total_quantity", "remaining_quantity", "conversion_rate")
            if recursive_get(data, (key,)) is not None
        }
        if not metrics and status is None and not data:
            content = "优惠券表现接口未返回足够指标，样本不足，无法得出结论。"
            outcome = "INSUFFICIENT_DATA"
        else:
            content = "优惠券表现（引用工具数据）：" + kv_text(
                [("优惠券", coupon_id), ("状态", status), ("统计区间", f"{start or '-'} ~ {end or '-'}" if (start or end) else None), *list(metrics.items())]
            )
            outcome = "COUPON_PERFORMANCE"
        citations = [{"source": "analyze_coupon_performance", "coupon_id": coupon_id, "from": start, "to": end, "data": metrics or {"status": status}}]
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_coupon_performance", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="analyze_coupon_performance", citations=citations
        )

    async def _check_risk(
        self,
        session: Session,
        run: AgentRun,
        state: dict[str, Any],
        goal: str,
        payload: dict[str, Any],
        activity_id: str,
        coupon_id: str,
    ) -> None:
        args: dict[str, Any] = {}
        if activity_id and is_uuid_text(activity_id):
            args["activity_id"] = activity_id
        if coupon_id and is_uuid_text(coupon_id):
            args["coupon_id"] = coupon_id
        sku_id = payload.get("sku_id") or (state.get("entities") or {}).get("sku_id")
        if isinstance(sku_id, str) and is_uuid_text(sku_id):
            args["sku_id"] = sku_id
        if not args:
            await self._finish_clarification(
                session, run, state, "检查促销风险需要 activity_id、coupon_id 或 sku_id 之一。"
            )
            return
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"promotion_risk:{json.dumps(args, sort_keys=True)}",
            tool_name="check_promotion_risk",
            args=args,
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="促销风险")
            return
        data = result.data
        conflict = bool(recursive_get(data, ("conflict", "evidence_conflict"), default=False))
        evidence = {
            key: recursive_get(data, (key,))
            for key in ("risk_level", "risk_levels", "risks", "warnings", "reasons", "evidence", "conflicts", "suggestions")
            if recursive_get(data, (key,)) is not None
        }
        citations = [{"source": "check_promotion_risk", "data": evidence, "args": args}] if evidence else []
        if citations:
            state["citations"] = citations
            state.setdefault(self.state_key, {})["citations"] = citations
        if conflict:
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PROMOTION_RISK_CONFLICT",
                message="促销风险证据存在冲突，未得出确定性结论，已转人工复核；未执行任何发布或增加库存/数量操作。",
                error_code=None,
                transfer_reason="promotion_risk_conflict",
            )
            return
        if not evidence:
            content = "促销风险接口未返回足够证据，样本不足，无法给出风险结论。"
            outcome = "INSUFFICIENT_DATA"
        else:
            content = "促销风险检查（引用工具证据）：" + kv_text(list(evidence.items()))
            outcome = "PROMOTION_RISK"
        analysis = await self._model_analyze(
            session, run, state, purpose="marketing_risk", facts={"args": args, "data": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action="check_promotion_risk", citations=citations
        )

    # ------------------------------------------------------------- verify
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
        kind = str(verify.get("action_kind") or "flash_publish")
        args = pending.get("args") if isinstance(pending.get("args"), dict) else {}
        action_type = str(pending.get("action_type") or kind)
        event_type = event.get("event_type") if isinstance(event, dict) else None
        is_coupon = kind.startswith("coupon")
        if is_coupon:
            coupon_id = str(verify.get("coupon_id") or args.get("coupon_id") or (state.get("entities") or {}).get("coupon_id") or "")
            if not coupon_id or not is_uuid_text(coupon_id):
                await self._finish_success(
                    session, run, state,
                    outcome="COUPON_ACTION_UNVERIFIED",
                    content="优惠券动作已有结果，但缺少优惠券标识无法验证，请以优惠券状态为准。",
                    action=action_type,
                    verification={"verified": False, "coupon_id": None},
                )
                return
            result = await self._invoke_tool(
                session, run, state,
                logical_id=f"verify_coupon:{coupon_id}:{pending.get('approval_id') or action_type}",
                tool_name="analyze_coupon_performance",
                args={"coupon_id": coupon_id},
            )
        else:
            activity_id = str(verify.get("activity_id") or args.get("activity_id") or (state.get("entities") or {}).get("activity_id") or "")
            if not activity_id or not is_uuid_text(activity_id):
                await self._finish_success(
                    session, run, state,
                    outcome="FLASH_ACTION_UNVERIFIED",
                    content="秒杀活动动作已有结果，但缺少活动标识无法验证，请以秒杀活动状态为准。",
                    action=action_type,
                    verification={"verified": False, "activity_id": None},
                )
                return
            result = await self._invoke_tool(
                session, run, state,
                logical_id=f"verify_flash:{activity_id}:{pending.get('approval_id') or action_type}",
                tool_name="get_flash_sale_performance",
                args={"activity_id": activity_id},
            )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(
                session, run, state, result=result, what="优惠券状态" if is_coupon else "秒杀活动状态"
            )
            return
        data = result.data
        status = str(recursive_get(data, ("status", "coupon_status", "activity_status", "state"), default="") or "").upper()
        verification: dict[str, Any] = {
            "verified": False,
            "status": status,
            "event_type": event_type,
            "action_kind": kind,
            "coupon_id": verify.get("coupon_id") if is_coupon else None,
            "activity_id": verify.get("activity_id") if not is_coupon else None,
        }
        verified = False
        if kind.endswith("publish"):
            verified = status in {"ACTIVE", "SCHEDULED", "APPROVED", "ISSUED"}
            outcome = "COUPON_PUBLISHED" if is_coupon and verified else "FLASH_SALE_PUBLISHED" if verified else (
                "COUPON_PUBLISH_UNVERIFIED" if is_coupon else "FLASH_SALE_PUBLISH_UNVERIFIED"
            )
            content = (
                "活动/优惠券已发布，并已通过读取状态验证。"
                if verified
                else f"发布审批流程已有结果，但当前状态为 {status or '未知'}，未验证为已发布，请以活动状态为准。"
            )
        elif kind.endswith("quantity") or kind.endswith("stock"):
            stock_value = recursive_get(
                data,
                ("total_quantity", "remaining_quantity", "activity_stock", "remaining_stock", "stock", "quantity"),
            )
            verified = status in {"ACTIVE", "SCHEDULED", "APPROVED"} and stock_value is not None
            verification["observed_quantity"] = stock_value
            outcome = (
                "COUPON_QUANTITY_UPDATED" if is_coupon and verified else "FLASH_STOCK_UPDATED" if verified
                else ("COUPON_QUANTITY_UNVERIFIED" if is_coupon else "FLASH_STOCK_UNVERIFIED")
            )
            content = (
                "已通过读取活动数据验证数量/库存状态。"
                if verified
                else f"审批流程已有结果，但未能读取到可验证的数量/库存数据（状态：{status or '未知'}），请以活动配置为准。"
            )
        elif kind.endswith("pause"):
            verified = status in {"PAUSED", "STOPPED", "DISABLED"}
            outcome = "COUPON_PAUSED" if is_coupon and verified else "FLASH_SALE_PAUSED" if verified else (
                "COUPON_PAUSE_UNVERIFIED" if is_coupon else "FLASH_SALE_PAUSE_UNVERIFIED"
            )
            content = (
                "已暂停，并已通过读取状态验证。"
                if verified
                else f"暂停确认流程已有结果，但当前状态为 {status or '未知'}，未验证为 PAUSED，请以活动状态为准。"
            )
        elif kind.endswith("resume"):
            verified = status in {"ACTIVE", "SCHEDULED", "ENABLED", "RUNNING"}
            outcome = "COUPON_RESUMED" if is_coupon and verified else "FLASH_SALE_RESUMED" if verified else (
                "COUPON_RESUME_UNVERIFIED" if is_coupon else "FLASH_SALE_RESUME_UNVERIFIED"
            )
            content = (
                "已恢复，并已通过读取状态验证。"
                if verified
                else f"恢复确认流程已有结果，但当前状态为 {status or '未知'}，未验证为 ACTIVE/SCHEDULED，请以活动状态为准。"
            )
        elif kind.endswith("end"):
            verified = status in {"ENDED", "CLOSED", "EXPIRED", "FINISHED"}
            outcome = "COUPON_ENDED" if is_coupon and verified else "FLASH_SALE_ENDED" if verified else (
                "COUPON_END_UNVERIFIED" if is_coupon else "FLASH_SALE_END_UNVERIFIED"
            )
            content = (
                "已结束，并已通过读取状态验证。"
                if verified
                else f"结束确认流程已有结果，但当前状态为 {status or '未知'}，未验证为 ENDED，请以活动状态为准。"
            )
        else:
            verified = status in {"ACTIVE", "SCHEDULED", "PAUSED", "ENDED", "APPROVED"}
            outcome = "MARKETING_ACTION_VERIFIED" if verified else "MARKETING_ACTION_UNVERIFIED"
            content = (
                "营销动作已通过读取状态验证。"
                if verified
                else f"营销动作已有结果，当前状态为 {status or '未知'}，请以活动/优惠券状态为准。"
            )
        verification["verified"] = verified
        self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
        state.setdefault(self.state_key, {})["last_verification"] = verification
        state.setdefault(self.state_key, {})["stage"] = "RESUME_DONE"
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action=action_type, verification=verification
        )


__all__ = ["MarketingWorkflow"]
