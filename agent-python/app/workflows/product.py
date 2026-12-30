"""Product operations workflow (T24): read/listing/compliance, draft confirmation, publish/price/offline/rollback approval."""
from __future__ import annotations

import json
from typing import Any

from sqlalchemy.orm import Session

from app.core.errors import ErrorCode
from app.models.entities import AgentRun
from app.workflows.domain_base import (
    BusinessWorkflow,
    WorkflowAborted,
    collect_uuid_values,
    extract_int,
    extract_iso_datetime,
    extract_json_payload,
    extract_labeled_text,
    extract_labeled_uuid,
    extract_list,
    first_uuid_text,
    is_uuid_text,
    kv_text,
    pick,
    recursive_get,
    value_text,
)


def _parse_price_cents(goal: str, payload: dict[str, Any] | None = None) -> int | None:
    if payload:
        for key in ("new_price_cents", "price_cents"):
            value = payload.get(key)
            if isinstance(value, int) and value >= 0:
                return value
    import re

    cents = extract_int(goal, (r"new_price_cents", r"价格（分）", r"价格\(分\)", r"单价（分）"))
    if cents is not None:
        return cents
    match = re.search(r"(?:新价格|价格|单价|售价|秒杀价)\s*(?:为|是|[:：=])?\s*(\d+(?:\.\d+)?)\s*元", goal)
    if match:
        return int(round(float(match.group(1)) * 100))
    return extract_int(goal, (r"新价格", r"价格", r"单价", r"售价"))


class ProductWorkflow(BusinessWorkflow):
    workflow_name = "product_ops"
    skill_id = "product_ops"
    state_key = "product_workflow"
    domain = "PRODUCT"

    def _fallback_product_id(
        self, goal: str, payload: dict[str, Any], state: dict[str, Any]
    ) -> str:
        """Infer a lone product UUID only for actions that need a product entity."""

        entities = state.get("entities") or {}
        blocked = collect_uuid_values(payload, exclude_keys=("product_id",))
        for key in (
            "sku_id", "campaign_id", "activity_id", "coupon_id", "order_id",
            "anomaly_id", "batch_id", "finding_id",
        ):
            value = entities.get(key)
            if isinstance(value, str) and is_uuid_text(value):
                blocked.add(value.lower())
        candidate = first_uuid_text(goal, exclude=blocked)
        if candidate:
            entities["product_id"] = candidate
            return candidate
        return ""

    async def execute_new(self, session: Session, run: AgentRun, state: dict[str, Any]) -> None:
        goal = run.goal or ""
        lowered = goal.lower()
        entities = state.get("entities") or {}
        payload = extract_json_payload(goal) or {}
        product_id = str(payload.get("product_id") or "") or extract_labeled_uuid(
            goal, (r"商品\s*(?:ID|id|编号)?", r"产品\s*(?:ID|id|编号)?", r"product[_\s-]?id")
        )
        if not product_id and entities.get("product_id"):
            # Product workflow only uses payload/explicitly labeled product IDs; drop contextual guesses.
            entities.pop("product_id", None)
        if not state.get("allowed_tools"):
            await self._finish_manual(
                session,
                run,
                state,
                outcome="PERMISSION_DENIED",
                message="当前角色没有商品运营 Skill 权限，未执行任何读写操作。",
                error_code=ErrorCode.FORBIDDEN.value,
            )
            return
        if any(word in lowered for word in ("创建商品", "新建商品", "创建草稿", "创建商品草稿")) or (
            "商品草稿" in goal and "创建" in goal
        ):
            await self._create_draft(session, run, state, goal, payload)
            return
        if not product_id and any(word in lowered for word in ("政策", "规则", "sop", "规范")):
            await self._policy_query(session, run, state, goal)
            return
        if not product_id and any(
            word in lowered for word in ("列表", "查询商品", "list_products", "商品清单", "全部商品")
        ):
            await self._list_products(session, run, state, goal)
            return
        if not product_id:
            product_id = self._fallback_product_id(goal, payload, state)
        if product_id and any(word in lowered for word in ("更新", "修改", "编辑")) and any(
            word in lowered for word in ("草稿", "商品", "标题", "描述", "卖点")
        ):
            await self._update_draft(session, run, state, goal, payload, product_id)
            return
        if any(word in lowered for word in ("改价", "调价", "价格调整", "调整价格", "改价格")):
            await self._price_change(session, run, state, goal, payload, product_id)
            return
        if "回滚" in goal:
            await self._rollback(session, run, state, goal, payload, product_id)
            return
        if any(word in lowered for word in ("下架", "下线")):
            await self._offline(session, run, state, goal, payload, product_id)
            return
        if any(word in lowered for word in ("发布", "上架", "提交审核")):
            await self._publish(session, run, state, goal, payload, product_id)
            return
        if product_id:
            if any(word in lowered for word in ("listing", "文案", "合规", "检查")):
                await self._listing_or_compliance(session, run, state, goal, payload, product_id)
            else:
                await self._read_detail(session, run, state, product_id)
            return
        if any(word in lowered for word in ("列表", "查询商品", "list_products", "商品清单", "全部商品")):
            await self._list_products(session, run, state, goal)
            return
        if any(word in lowered for word in ("政策", "规则", "sop", "规范")):
            await self._policy_query(session, run, state, goal)
            return
        await self._finish_clarification(
            session,
            run,
            state,
            "请提供商品 ID 或明确操作（查询、生成 listing、创建草稿、发布、改价、下架或回滚）。",
        )

    # ------------------------------------------------------------ parsing
    @staticmethod
    def _draft_payload(goal: str, payload: dict[str, Any]) -> dict[str, Any]:
        args: dict[str, Any] = {}
        title = payload.get("title") or extract_labeled_text(goal, (r"标题", r"title"))
        if title:
            args["title"] = str(title)
        for key, labels in {
            "spu_code": (r"spu_code", r"SPU"),
            "category_id": (r"category_id", r"类目"),
            "brand": (r"品牌", r"brand"),
            "description": (r"描述", r"description"),
        }.items():
            if payload.get(key) is not None:
                args[key] = payload[key]
            else:
                value = extract_labeled_text(goal, labels)
                if value:
                    args[key] = value
        for key in ("selling_points", "images", "skus"):
            if isinstance(payload.get(key), (list, dict)):
                args[key] = payload[key]
        for key in ("category_id",):
            if isinstance(args.get(key), str) and not is_uuid_text(args[key]):
                args.pop(key, None)
        return args

    async def _create_draft(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any]
    ) -> None:
        args = self._draft_payload(goal, payload)
        if not args.get("title"):
            await self._finish_clarification(session, run, state, "请提供商品草稿标题（title）后再创建草稿。")
            return
        analysis = await self._model_analyze(
            session, run, state, purpose="product_create_draft", facts={"action": "create_product_draft", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session,
            run,
            state,
            logical_id=f"create_draft:{args['title']}",
            tool_name="create_product_draft",
            args=args,
            stage="WAITING_DRAFT_CONFIRMATION",
            verify={"action_kind": "draft"},
        )
        await self._verify_write_result(session, run, state, {"action_type": "CREATE_PRODUCT_DRAFT", "args": args, "verify": {"action_kind": "draft"}}, None, result.data)

    async def _update_draft(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], product_id: str
    ) -> None:
        if not is_uuid_text(product_id):
            await self._finish_clarification(session, run, state, "商品 ID 格式不正确，请提供有效 UUID。")
            return
        args: dict[str, Any] = {"product_id": product_id}
        title = payload.get("title") or extract_labeled_text(goal, (r"标题", r"title"))
        if title:
            args["title"] = str(title)
        for key, labels in {
            "brand": (r"品牌", r"brand"),
            "description": (r"描述", r"description"),
            "category_id": (r"category_id", r"类目"),
        }.items():
            value = payload.get(key) or extract_labeled_text(goal, labels)
            if value:
                args[key] = value
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"商品版本"))
        if expected is not None:
            args["expected_version"] = expected
        for key in ("selling_points", "images", "skus"):
            if isinstance(payload.get(key), list):
                args[key] = payload[key]
        analysis = await self._model_analyze(
            session, run, state, purpose="product_update_draft", facts={"action": "update_product_draft", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session,
            run,
            state,
            logical_id=f"update_draft:{product_id}:{json.dumps(args, sort_keys=True, ensure_ascii=False)[:40]}",
            tool_name="update_product_draft",
            args=args,
            stage="WAITING_DRAFT_CONFIRMATION",
            verify={"action_kind": "draft", "product_id": product_id},
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "UPDATE_PRODUCT_DRAFT", "args": args, "verify": {"action_kind": "draft", "product_id": product_id}},
            None,
            result.data,
        )

    async def _publish(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], product_id: str
    ) -> None:
        if not product_id or not is_uuid_text(product_id):
            await self._finish_clarification(session, run, state, "请提供要发布/上架的商品 ID（UUID）。")
            return
        args: dict[str, Any] = {"product_id": product_id}
        for key in ("version_no", "expected_version"):
            value = payload.get(key)
            if not isinstance(value, int):
                labels = (r"version_no", r"版本号", r"商品版本") if key == "version_no" else (r"expected_version", r"期望版本")
                value = extract_int(goal, labels)
            if value is not None:
                args[key] = value
        analysis = await self._model_analyze(
            session, run, state, purpose="product_publish", facts={"action": "propose_product_publish", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session,
            run,
            state,
            logical_id=f"publish:{product_id}:{args.get('version_no', '-')}:{args.get('expected_version', '-')}",
            tool_name="propose_product_publish",
            args=args,
            stage="WAITING_PUBLISH_APPROVAL",
            verify={"action_kind": "publish", "product_id": product_id},
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "PUBLISH_PRODUCT", "args": args, "verify": {"action_kind": "publish", "product_id": product_id}},
            None,
            result.data,
        )

    async def _price_change(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], product_id: str
    ) -> None:
        if not product_id or not is_uuid_text(product_id):
            await self._finish_clarification(session, run, state, "请提供要改价的商品 ID（UUID）。")
            return
        sku_prices = payload.get("sku_prices")
        args: dict[str, Any] = {"product_id": product_id}
        if not isinstance(sku_prices, list) or not sku_prices:
            sku_id = str((state.get("entities") or {}).get("sku_id") or "") or extract_labeled_uuid(
                goal, (r"sku\s*(?:ID|id|编号)?", r"规格\s*(?:ID|id|编号)?")
            )
            price = _parse_price_cents(goal, payload)
            if not sku_id:
                read = await self._invoke_tool(
                    session, run, state,
                    logical_id=f"read_for_price:{product_id}",
                    tool_name="get_product",
                    args={"product_id": product_id},
                )
                if read.status != "OK" or not isinstance(read.data, dict):
                    await self._finish_tool_failure(session, run, state, result=read, what="商品")
                    return
                skus = extract_list(read.data, ("skus", "sku_list"))
                if skus and isinstance(skus[0], dict):
                    sku_id = str(pick(skus[0], "id", "sku_id", default="") or "")
            if not sku_id or not is_uuid_text(sku_id) or price is None:
                await self._finish_clarification(
                    session, run, state, "请提供 SKU ID 与新价格（如：SKU <uuid>，新价格 8900 分）。"
                )
                return
            sku_prices = [{"sku_id": sku_id, "new_price_cents": int(price)}]
        args["sku_prices"] = sku_prices
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"商品版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="product_price_change", facts={"action": "propose_product_price_change", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session,
            run,
            state,
            logical_id=f"price:{product_id}:{json.dumps(args['sku_prices'], sort_keys=True)}",
            tool_name="propose_product_price_change",
            args=args,
            stage="WAITING_PRICE_APPROVAL",
            verify={"action_kind": "price", "product_id": product_id},
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "UPDATE_PRODUCT_PRICE", "args": args, "verify": {"action_kind": "price", "product_id": product_id}},
            None,
            result.data,
        )

    async def _offline(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], product_id: str
    ) -> None:
        if not product_id or not is_uuid_text(product_id):
            await self._finish_clarification(session, run, state, "请提供要下架的商品 ID（UUID）。")
            return
        args: dict[str, Any] = {"product_id": product_id}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本", r"商品版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="product_offline", facts={"action": "propose_product_offline", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"offline:{product_id}:{args.get('expected_version', '-')}",
            tool_name="propose_product_offline",
            args=args,
            stage="WAITING_OFFLINE_APPROVAL",
            verify={"action_kind": "offline", "product_id": product_id},
        )
        await self._verify_write_result(
            session, run, state,
            {"action_type": "OFFLINE_PRODUCT", "args": args, "verify": {"action_kind": "offline", "product_id": product_id}},
            None,
            result.data,
        )

    async def _rollback(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], product_id: str
    ) -> None:
        if not product_id or not is_uuid_text(product_id):
            await self._finish_clarification(session, run, state, "请提供要回滚的商品 ID（UUID）与目标版本号。")
            return
        target = payload.get("target_version_no")
        if not isinstance(target, int):
            target = extract_int(goal, (r"target_version_no", r"目标版本号?", r"回滚到版本", r"回滚版本"))
        if target is None:
            import re as _re
            match = _re.search(r"(?:到|至)\s*版本\s*[:：=]?\s*(\d+)", goal)
            if match:
                target = int(match.group(1))
        if target is None:
            await self._finish_clarification(session, run, state, "请提供回滚目标版本号（target_version_no）。")
            return
        args: dict[str, Any] = {"product_id": product_id, "target_version_no": int(target)}
        expected = payload.get("expected_version")
        if not isinstance(expected, int):
            expected = extract_int(goal, (r"expected_version", r"期望版本"))
        if expected is not None:
            args["expected_version"] = expected
        analysis = await self._model_analyze(
            session, run, state, purpose="product_rollback", facts={"action": "propose_product_rollback", "args": args}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        result = await self._invoke_write(
            session, run, state,
            logical_id=f"rollback:{product_id}:{target}",
            tool_name="propose_product_rollback",
            args=args,
            stage="WAITING_ROLLBACK_APPROVAL",
            verify={"action_kind": "rollback", "product_id": product_id, "target_version_no": int(target)},
        )
        await self._verify_write_result(
            session, run, state,
            {
                "action_type": "ROLLBACK_PRODUCT_VERSION",
                "args": args,
                "verify": {"action_kind": "rollback", "product_id": product_id, "target_version_no": int(target)},
            },
            None,
            result.data,
        )

    # ------------------------------------------------------------- read paths
    async def _policy_query(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str
    ) -> None:
        result, items, no_answer, conflict = await self._retrieve_knowledge(
            session, run, state,
            logical_prefix="product_policy",
            tool_name="search_policy",
            query=goal[:500],
        )
        if result.status != "OK":
            await self._finish_tool_failure(session, run, state, result=result, what="商品政策知识库")
            return
        if conflict:
            await self._finish_manual(
                session, run, state,
                outcome="RAG_CONFLICT",
                message="检索到的商品政策依据存在冲突，未得出确定性结论，已转人工核实。",
                error_code=None, transfer_reason="product_rag_conflict",
            )
            return
        if no_answer:
            await self._finish_manual(
                session, run, state,
                outcome="RAG_NO_ANSWER",
                message="未检索到可靠的商品政策依据，无法给出确定性结论，已转人工处理。",
                error_code=ErrorCode.RAG_NO_ANSWER.value,
                transfer_reason="product_rag_no_answer",
            )
            return
        lines = []
        for index, item in enumerate(items[:5], start=1):
            title = item.get("title") or item.get("document_id") or "知识文档"
            snippet = str(item.get("content") or item.get("snippet") or "")[:300]
            lines.append(f"[{index}] {title}：{snippet}")
        content = "商品政策/规则检索结果：\n" + "\n".join(lines) + self._citation_footer(items)
        analysis = await self._model_analyze(
            session, run, state, purpose="product_policy", facts={"query": goal[:500], "items": items[:5]}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state,
            outcome="PRODUCT_POLICY",
            content=content,
            action="search_policy",
            citations=items,
        )

    async def _list_products(self, session: Session, run: AgentRun, state: dict[str, Any], goal: str) -> None:
        args: dict[str, Any] = {}
        payload = extract_json_payload(goal) or {}
        if isinstance(payload, dict):
            for key in ("status", "category_id", "keyword", "page", "page_size"):
                if payload.get(key) is not None:
                    args[key] = payload[key]
        keyword = extract_labeled_text(goal, (r"关键词", r"keyword", r"关键字"))
        if keyword and "keyword" not in args:
            args["keyword"] = keyword
        result = await self._invoke_tool(
            session, run, state, logical_id="list_products", tool_name="list_products", args=args
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="商品列表")
            return
        items = extract_list(result.data, ("items", "products", "list", "records"))
        lines = []
        for item in items[:10]:
            if isinstance(item, dict):
                lines.append(
                    kv_text(
                        [
                            ("商品", pick(item, "id", "product_id", "title")),
                            ("标题", pick(item, "title", "name")),
                            ("状态", pick(item, "status")),
                        ]
                    )
                )
        content = (
            f"共查询到 {len(items)} 个商品。" + ("\n" + "\n".join(lines) if lines else "当前无商品数据。")
        )
        analysis = await self._model_analyze(
            session, run, state, purpose="product_list", facts={"items": items[:10], "count": len(items)}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(session, run, state, outcome="PRODUCT_LIST", content=content, action="list_products")

    async def _read_detail(self, session: Session, run: AgentRun, state: dict[str, Any], product_id: str) -> None:
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"get_product:{product_id}",
            tool_name="get_product",
            args={"product_id": product_id},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="商品")
            return
        data = result.data
        content = kv_text(
            [
                ("商品ID", pick(data, "id", "product_id", default=product_id)),
                ("标题", pick(data, "title", "name")),
                ("状态", pick(data, "status")),
                ("版本", pick(data, "current_version_no", "version_no", "version")),
                ("品牌", pick(data, "brand")),
            ]
        )
        analysis = await self._model_analyze(
            session, run, state, purpose="product_detail", facts={"product": data}
        )
        await self._apply_model_handoff(session, run, state, analysis)
        await self._finish_success(
            session, run, state, outcome="PRODUCT_DETAIL", content=content or f"已查询商品 {product_id}。", action="get_product"
        )

    async def _listing_or_compliance(
        self, session: Session, run: AgentRun, state: dict[str, Any], goal: str, payload: dict[str, Any], product_id: str
    ) -> None:
        product_result = await self._invoke_tool(
            session, run, state,
            logical_id=f"get_product:{product_id}",
            tool_name="get_product",
            args={"product_id": product_id},
        )
        if product_result.status != "OK" or not isinstance(product_result.data, dict):
            await self._finish_tool_failure(session, run, state, result=product_result, what="商品")
            return
        product = product_result.data
        version_no = payload.get("version_no") if isinstance(payload.get("version_no"), int) else extract_int(
            goal, (r"version_no", r"版本号", r"版本")
        )
        compliance_args: dict[str, Any] = {"product_id": product_id}
        if version_no is not None:
            compliance_args["version_no"] = version_no
        compliance_result = await self._invoke_tool(
            session, run, state,
            logical_id=f"compliance:{product_id}:{version_no or '-'}",
            tool_name="check_product_compliance",
            args=compliance_args,
        )
        if compliance_result.status != "OK" or not isinstance(compliance_result.data, dict):
            await self._finish_tool_failure(session, run, state, result=compliance_result, what="商品合规状态")
            return
        compliance = compliance_result.data
        if any(word in goal.lower() for word in ("合规", "compliance")) and not any(
            word in goal.lower() for word in ("listing", "文案")
        ):
            analysis = await self._model_analyze(
                session, run, state, purpose="product_compliance", facts={"product": product, "compliance": compliance}
            )
            await self._apply_model_handoff(session, run, state, analysis)
            content = "商品合规检查结果：" + kv_text(
                [
                    ("商品ID", product_id),
                    ("合规状态", pick(compliance, "status", "result") or compliance.get("passed")),
                    ("问题", pick(compliance, "issues", "errors", "reasons")),
                ]
            )
            await self._finish_success(
                session, run, state, outcome="COMPLIANCE_CHECK", content=content, action="check_product_compliance"
            )
            return
        listing_args: dict[str, Any] = {"product_id": product_id}
        if isinstance(payload.get("style"), str):
            listing_args["style"] = payload["style"]
        style = extract_labeled_text(goal, (r"风格", r"style"))
        if style:
            listing_args["style"] = style
        current_title = pick(product, "title", "name")
        if isinstance(payload.get("current_content"), str):
            listing_args["current_content"] = payload["current_content"]
        elif isinstance(current_title, str) and current_title:
            listing_args["current_content"] = current_title
        listing_result = await self._invoke_tool(
            session, run, state,
            logical_id=f"generate_listing:{product_id}:{json.dumps(listing_args, sort_keys=True)}",
            tool_name="generate_listing",
            args=listing_args,
        )
        if listing_result.status != "OK" or not isinstance(listing_result.data, dict):
            await self._finish_tool_failure(session, run, state, result=listing_result, what="listing 建议")
            return
        analysis = await self._model_analyze(
            session,
            run,
            state,
            purpose="product_listing",
            facts={"product": product, "compliance": compliance, "listing": listing_result.data},
        )
        await self._apply_model_handoff(session, run, state, analysis)
        suggestions = listing_result.data.get("suggestions")
        content = (
            "Listing 建议（仅建议，未写入商品实体）："
            + "\n"
            + json.dumps(suggestions if suggestions is not None else listing_result.data, ensure_ascii=False, sort_keys=True)[:2000]
        )
        await self._finish_success(
            session, run, state, outcome="LISTING_SUGGESTION", content=content, action="generate_listing"
        )

    # ------------------------------------------------------ resume/verification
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
        kind = str(verify.get("action_kind") or "detail")
        args = pending.get("args") if isinstance(pending.get("args"), dict) else {}
        event_payload = event.get("payload") if isinstance(event, dict) and isinstance(event.get("payload"), dict) else {}
        action_type = str(pending.get("action_type") or "")
        is_create_draft = action_type == "CREATE_PRODUCT_DRAFT"
        product_id = str(
            verify.get("product_id")
            or args.get("product_id")
            or pick(direct_data if isinstance(direct_data, dict) else {}, "product_id", "id")
            or (
                ""
                if is_create_draft
                else (event_payload.get("biz_id") if is_uuid_text(event_payload.get("biz_id")) else "")
            )
            or ""
        )
        if kind == "draft" and not product_id:
            candidate = pick(direct_data if isinstance(direct_data, dict) else {}, "product_id", "id")
            if is_uuid_text(candidate):
                product_id = str(candidate)
            elif not is_create_draft and is_uuid_text(event_payload.get("biz_id")):
                product_id = str(event_payload["biz_id"])
        if kind == "draft" and not product_id:
            # CREATE_PRODUCT_DRAFT 的审批 biz_id 不是商品 ID；按 spu_code 回查刚创建的商品。
            spu_code = str(args.get("spu_code") or "").strip()
            if spu_code:
                lookup = await self._invoke_tool(
                    session, run, state,
                    logical_id=f"lookup_draft:{spu_code}:{pending.get('approval_id') or pending.get('action_type') or 'draft'}",
                    tool_name="list_products",
                    args={"keyword": spu_code, "page": 1, "page_size": 10},
                )
                if lookup.status == "OK" and isinstance(lookup.data, dict):
                    items = extract_list(lookup.data, ("items", "products", "list", "records"))
                    matched_ids = [
                        str(pick(item, "id", "product_id", default=""))
                        for item in items
                        if isinstance(item, dict)
                        and str(pick(item, "spu_code", "spuCode", default="")) == spu_code
                    ]
                    if len(matched_ids) == 1 and is_uuid_text(matched_ids[0]):
                        product_id = matched_ids[0]
        if not product_id or not is_uuid_text(product_id):
            self._record_verification(
                state, f"{self.workflow_name}_resume_verified", False,
                {"action_kind": kind, "reason": "product_id_missing_or_unverified"},
            )
            await self._finish_success(
                session, run, state,
                outcome=f"{pending.get('action_type') or 'PRODUCT_ACTION'}_UNVERIFIED",
                content="动作请求已有结果，但缺少商品标识，无法读取商品状态验证，请以商品详情为准。",
                action=str(pending.get("action_type") or kind),
                verification={"verified": False, "product_id": None},
            )
            return
        result = await self._invoke_tool(
            session, run, state,
            logical_id=f"verify_product:{product_id}:{pending.get('approval_id') or pending.get('action_type') or kind}",
            tool_name="get_product",
            args={"product_id": product_id},
        )
        if result.status != "OK" or not isinstance(result.data, dict):
            await self._finish_tool_failure(session, run, state, result=result, what="商品状态")
            return
        data = result.data
        status = str(recursive_get(data, ("status", "product_status", "state"), default="") or "").upper()
        version = recursive_get(data, ("current_version_no", "version_no", "version"))
        verified = False
        outcome = ""
        content = ""
        action_type = str(pending.get("action_type") or kind)
        if kind == "publish":
            if status == "ONLINE":
                verified = True
                outcome = "PUBLISH_VERIFIED"
                content = "商品已发布，已通过读取商品状态验证为 ONLINE。"
            else:
                outcome = "PUBLISH_UNVERIFIED"
                content = f"发布审批流程已有结果，但读取到商品状态为 {status or '未知'}，尚未验证为 ONLINE，请以商品详情为准。"
        elif kind == "price":
            expected_prices = args.get("sku_prices") if isinstance(args.get("sku_prices"), list) else []
            observed_skus = extract_list(data, ("skus", "sku_list")) or (
                data.get("skus") if isinstance(data.get("skus"), list) else []
            )
            matched = 0
            checked = 0
            for expected in expected_prices:
                if not isinstance(expected, dict):
                    continue
                checked += 1
                sku_id = str(pick(expected, "sku_id", default=""))
                price = pick(expected, "new_price_cents")
                for sku in observed_skus:
                    if not isinstance(sku, dict):
                        continue
                    if str(pick(sku, "id", "sku_id", default="")) == sku_id:
                        observed_price = pick(sku, "price_cents", "price")
                        if observed_price is not None and int(observed_price) == int(price):
                            matched += 1
                        break
            verified = checked > 0 and matched == checked
            outcome = "PRICE_VERIFIED" if verified else "PRICE_UNVERIFIED"
            content = (
                "商品价格变更已通过读取 SKU 价格验证。"
                if verified
                else "改价审批流程已有结果，但未在商品 SKU 中验证到全部新价格，请以商品详情为准。"
            )
        elif kind == "offline":
            verified = status == "OFFLINE"
            outcome = "OFFLINE_VERIFIED" if verified else "OFFLINE_UNVERIFIED"
            content = (
                "商品已下架，已通过读取商品状态验证为 OFFLINE。"
                if verified
                else f"下架审批流程已有结果，但读取到商品状态为 {status or '未知'}，尚未验证为 OFFLINE，请以商品详情为准。"
            )
        elif kind == "rollback":
            target = verify.get("target_version_no") or args.get("target_version_no")
            try:
                current_version = int(version) if version is not None else None
                target_int = int(target) if target is not None else None
            except (TypeError, ValueError):
                current_version, target_int = None, None
            verified = current_version is not None and target_int is not None and current_version == target_int
            outcome = "ROLLBACK_VERIFIED" if verified else "ROLLBACK_UNVERIFIED"
            content = (
                f"商品版本回滚已通过读取版本号验证（版本 {current_version}）。"
                if verified
                else f"回滚审批流程已有结果，但当前商品版本为 {value_text(version)}，未验证达到目标版本 {value_text(target)}，请以商品详情为准。"
            )
        else:  # draft create/update confirmation
            verified = status in {"DRAFT", "PENDING_REVIEW", "ONLINE", "OFFLINE", ""} or status != "DELETED"
            outcome = "DRAFT_VERIFIED" if verified else "DRAFT_UNVERIFIED"
            content = (
                "商品草稿动作已完成，并已通过读取商品记录验证。"
                if verified
                else f"草稿确认动作已有结果，但商品状态为 {status or '未知'}，请以商品详情为准。"
            )
        verification = {
            "verified": verified,
            "product_id": product_id,
            "status": status or None,
            "version": version,
            "event_type": event.get("event_type") if isinstance(event, dict) else None,
            "action_kind": kind,
        }
        self._record_verification(state, f"{self.workflow_name}_resume_verified", verified, verification)
        state.setdefault(self.state_key, {})["last_verification"] = verification
        state.setdefault(self.state_key, {})["stage"] = "RESUME_DONE"
        await self._finish_success(
            session, run, state, outcome=outcome, content=content, action=action_type, verification=verification
        )


__all__ = ["ProductWorkflow"]
