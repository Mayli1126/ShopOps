"""Workflows for Agent runs (T24)."""
from app.workflows.registry import (
    WorkflowEntry,
    WorkflowRegistry,
    create_default_workflow_registry,
    is_customer_service_goal,
)

__all__ = [
    "WorkflowEntry",
    "WorkflowRegistry",
    "create_default_workflow_registry",
    "is_customer_service_goal",
]
