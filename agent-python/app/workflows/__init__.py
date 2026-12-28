"""Workflows for Agent runs (T24)."""
from app.workflows.registry import (
    WorkflowEntry,
    WorkflowRegistry,
    create_default_workflow_registry,
    is_ads_goal,
    is_anomaly_goal,
    is_customer_service_goal,
    is_inventory_goal,
    is_marketing_goal,
    is_mcp_goal,
    is_product_goal,
)

__all__ = [
    "WorkflowEntry",
    "WorkflowRegistry",
    "create_default_workflow_registry",
    "is_ads_goal",
    "is_anomaly_goal",
    "is_customer_service_goal",
    "is_inventory_goal",
    "is_marketing_goal",
    "is_mcp_goal",
    "is_product_goal",
]
