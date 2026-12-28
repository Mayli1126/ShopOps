"""Knowledge API authorization using live Java store authz."""
from __future__ import annotations

from typing import Any

from app.core.auth import AuthenticatedUser
from app.core.errors import AppError, ErrorCode
from app.tools.java_client import JavaClientError

STORE_READ_ROLES = frozenset({"STORE_ADMIN", "OPS", "CS", "APPROVER"})
STORE_MANAGE_ROLES = frozenset({"STORE_ADMIN", "OPS"})


class KnowledgeAccessService:
    def __init__(self, java_client: Any) -> None:
        self.java_client = java_client

    @staticmethod
    def require_platform_admin(user: AuthenticatedUser) -> None:
        if (user.platform_role or "").upper() != "PLATFORM_ADMIN":
            raise AppError(
                ErrorCode.FORBIDDEN,
                "platform administrator role is required for global knowledge documents",
                stage="knowledge_authz",
            )

    async def require_store(
        self,
        *,
        user: AuthenticatedUser,
        store_id: str,
        trace_id: str,
        manage: bool = False,
    ) -> list[str]:
        try:
            decision = await self.java_client.check_authz(
                user_id=user.user_id,
                store_id=str(store_id),
                trace_id=trace_id,
            )
        except JavaClientError as exc:
            raise AppError(
                exc.code,
                exc.message,
                http_status=exc.http_status,
                stage=exc.stage,
            ) from exc
        if not decision.allowed:
            raise AppError(
                ErrorCode.CROSS_STORE_ACCESS,
                "user is not an active member of the store",
                stage="knowledge_authz",
            )
        roles = {str(role).upper() for role in decision.roles}
        allowed_roles = STORE_MANAGE_ROLES if manage else STORE_READ_ROLES
        if not roles.intersection(allowed_roles):
            raise AppError(
                ErrorCode.FORBIDDEN,
                "role cannot access this knowledge operation",
                stage="knowledge_authz",
            )
        return sorted(roles)

    async def require_document_access(
        self,
        *,
        user: AuthenticatedUser,
        document_any: Any,
        trace_id: str,
        manage: bool = False,
    ) -> None:
        if isinstance(document_any, dict):
            store_id = document_any.get("store_id")
        else:
            store_id = getattr(document_any, "store_id", None)
        if store_id is None:
            self.require_platform_admin(user)
            return
        await self.require_store(
            user=user,
            store_id=str(store_id),
            trace_id=trace_id,
            manage=manage,
        )
