"""T25 execution-mode routing."""
from app.routing.router import (
    CANONICAL_DOMAINS,
    ROUTER_PROMPT_VERSION,
    ROUTER_PURPOSE,
    RoutingDecision,
    contains_injection,
    detect_domains,
    parse_router_json,
    route_execution_mode,
)

__all__ = [
    "CANONICAL_DOMAINS",
    "ROUTER_PROMPT_VERSION",
    "ROUTER_PURPOSE",
    "RoutingDecision",
    "contains_injection",
    "detect_domains",
    "parse_router_json",
    "route_execution_mode",
]
