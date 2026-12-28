"""Minimal MCP Server façade over Streamable HTTP JSON-RPC (T24 P1)."""
from __future__ import annotations

import json
from typing import Any, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Request, Response
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field

from app import __version__
from app.api.deps import bearer_token_from_request, get_current_user
from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.core.ids import new_uuid7_str
from app.observability.redaction import redact_value
from app.rag.knowledge_service import KnowledgeService
from app.runtime.run_service import RunAccessService
from app.tools.contracts import ToolGatewayResult
from app.tools.gateway import ToolGateway
from app.tools.java_client import JavaClientError
from app.tools.native import KnowledgeServiceRetriever, NativeToolExecutor

router = APIRouter(prefix="/api/agent", tags=["mcp"])


class JsonRpcRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    jsonrpc: Literal["2.0"]
    id: str | int | None = None
    method: str = Field(min_length=1)
    params: dict[str, Any] | None = None


def _jsonrpc_result(request_id: Any, result: Any) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": request_id, "result": result}


def _jsonrpc_error(request_id: Any, code: int, message: str, data: Any | None = None) -> dict[str, Any]:
    payload: dict[str, Any] = {"code": code, "message": message}
    if data is not None:
        payload["data"] = data
    return {"jsonrpc": "2.0", "id": request_id, "error": payload}


def _trace_id(request: Request) -> str:
    return str(getattr(request.state, "trace_id", "") or "")


class McpServer:
    def __init__(self, request: Request) -> None:
        self.request = request
        self.state = request.app.state

    async def _authorize(self, user: AuthenticatedUser, store_id: UUID) -> list[str]:
        access = RunAccessService(self.state.java_client)
        decision = await access.check_store(
            user=user,
            store_id=str(store_id),
            trace_id=_trace_id(self.request),
        )
        return sorted({str(role).upper() for role in decision.roles})

    def _resolve_scope(self, roles: list[str], params: dict[str, Any] | None) -> tuple[list[str], dict[str, Any]]:
        params = params or {}
        skill = params.get("skill") or self.request.headers.get("x-mcp-skill")
        scope = params.get("mcp_scope") or params.get("scope") or self.request.headers.get("x-mcp-scope")
        if isinstance(scope, str):
            scope = [item.strip() for item in scope.split(",") if item.strip()]
        resolver = self.state.skill_resolver
        if skill and resolver.skill_registry.get(str(skill).strip().lower()) is None:
            raise AppError(ErrorCode.VALIDATION_ERROR, "unknown skill", stage="mcp")
        resolution = resolver.resolve(
            roles,
            domain=None if skill else "GENERAL",
            agent_name=str(skill).strip().lower() if skill else None,
            mcp_scope=scope,
        )
        return resolution.allowed_tools, dict(resolution)

    async def handle(
        self,
        payload: JsonRpcRequest,
        *,
        user: AuthenticatedUser,
        store_id: UUID,
    ) -> tuple[dict[str, Any] | None, int]:
        request_id = payload.id
        method = payload.method
        params = payload.params or {}
        if method == "notifications/initialized":
            return None, 202
        if method == "initialize":
            return (
                _jsonrpc_result(
                    request_id,
                    {
                        "protocolVersion": "2024-11-05",
                        "capabilities": {"tools": {}},
                        "serverInfo": {"name": "shopops-agent-mcp", "version": __version__},
                    },
                ),
                200,
            )
        if method == "ping":
            return _jsonrpc_result(request_id, {}), 200
        if method not in {"tools/list", "tools/call"}:
            return _jsonrpc_error(request_id, -32601, "method not found"), 200

        roles = await self._authorize(user, store_id)
        try:
            allowed_tools, _resolution = self._resolve_scope(roles, params)
        except AppError as exc:
            return _jsonrpc_error(request_id, -32602, exc.message, {"error_code": exc.code.value}), 200
        allowed_set = set(allowed_tools)
        registry = self.state.tool_registry

        if method == "tools/list":
            tools = []
            for tool in registry.all_tools():
                if tool.name not in allowed_set:
                    continue
                tools.append(
                    {
                        "name": tool.name,
                        "description": tool.description,
                        "inputSchema": tool.input_schema,
                    }
                )
            return _jsonrpc_result(request_id, {"tools": tools}), 200

        # tools/call
        tool_name = params.get("name")
        arguments = params.get("arguments", {})
        if not isinstance(tool_name, str) or not tool_name.strip():
            return _jsonrpc_error(request_id, -32602, "tool name is required"), 200
        if not isinstance(arguments, dict):
            return _jsonrpc_error(request_id, -32602, "tool arguments must be an object"), 200
        if tool_name not in allowed_set:
            return _jsonrpc_error(request_id, -32602, "tool is not allowed by skill or role scope"), 200
        if registry.get(tool_name) is None:
            return _jsonrpc_error(request_id, -32602, "tool is not registered"), 200

        trace_id = _trace_id(self.request)
        run_id = new_uuid7_str()
        try:
            credential = await self.state.java_client.issue_delegation(
                user_jwt=bearer_token_from_request(self.request),
                store_id=str(store_id),
                run_id=run_id,
                trace_id=trace_id,
            )
        except JavaClientError as exc:
            return (
                _jsonrpc_error(
                    request_id,
                    -32000,
                    "unable to issue run delegation credential",
                    {"error_code": exc.code.value},
                ),
                200,
            )
        gateway = ToolGateway(
            registry=registry,
            java_client=self.state.java_client,
            native_executor=NativeToolExecutor(
                KnowledgeServiceRetriever(self.state.knowledge_service),
                rag_default_top_k=int(getattr(self.state.settings, "rag_top_k", 8)),
            ),
        )
        result: ToolGatewayResult = await gateway.invoke(
            run_id=run_id,
            step_no=0,
            call_id=new_uuid7_str(),
            tool_name=tool_name,
            args=dict(arguments),
            delegated_token=credential.delegation_token,
            caller_roles=roles,
            trace_id=trace_id,
            agent_name="mcp",
            store_id=str(store_id),
            user_id=user.user_id,
            credential_expires_at=credential.expires_at,
            allowed_tools=allowed_tools,
            call_store=None,
        )
        structured = {
            "status": result.status,
            "data": redact_value(result.data),
            "error_code": result.error_code,
            "approval_id": result.approval_id,
            "message": result.message,
        }
        return (
            _jsonrpc_result(
                request_id,
                {
                    "content": [
                        {
                            "type": "text",
                            "text": json.dumps(structured, ensure_ascii=False, sort_keys=True),
                        }
                    ],
                    "structuredContent": structured,
                    "isError": result.status in {"FAILED", "REJECTED"},
                },
            ),
            200,
        )


@router.post("/mcp")
async def mcp_endpoint(
    request: Request,
    payload: JsonRpcRequest,
    user: AuthenticatedUser = Depends(get_current_user),
    store_id: UUID = Header(..., alias="X-Store-Id"),
):
    server = McpServer(request)
    response_payload, status_code = await server.handle(payload, user=user, store_id=store_id)
    if response_payload is None:
        return Response(status_code=status_code)
    accept = request.headers.get("accept", "")
    if "text/event-stream" in accept.lower():
        body = json.dumps(response_payload, ensure_ascii=False, separators=(",", ":"))
        event = f"event: message\ndata: {body}\n\n"

        async def stream():
            yield event

        return StreamingResponse(
            stream(),
            status_code=status_code,
            media_type="text/event-stream",
            headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
        )
    return JSONResponse(status_code=status_code, content=response_payload)
