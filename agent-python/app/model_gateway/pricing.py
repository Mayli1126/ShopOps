"""Model token pricing and cost accounting (microcents).

Default prices are yuan per million tokens. Numerically that equals
microcents per token: 1M input @0.8 yuan = 800,000 microcents.
Unknown models default to zero cost unless configured via MODEL_PRICING_JSON.
"""
from __future__ import annotations

import json
import logging
from collections.abc import Mapping
from dataclasses import dataclass
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from typing import Any

logger = logging.getLogger("shopops.model")

_ONE = Decimal("1")
_ZERO = Decimal("0")
_MISSING = object()


@dataclass(frozen=True)
class ModelPricing:
    """Prices are in yuan per million tokens (== microcents per token)."""

    input_price: Decimal
    cached_input_price: Decimal
    output_price: Decimal


DEFAULT_PRICING: dict[str, ModelPricing] = {
    "qwen3.8-flash": ModelPricing(
        input_price=Decimal("0.8"),
        cached_input_price=Decimal("0.1"),
        output_price=Decimal("2.7"),
    ),
    "deepseek-v4.1-flash-1214": ModelPricing(
        input_price=Decimal("1"),
        cached_input_price=Decimal("0.02"),
        output_price=Decimal("4"),
    ),
}

_INPUT_KEYS = (
    "input",
    "input_price",
    "input_per_million",
    "input_per_million_tokens",
    "input_yuan_per_million_tokens",
    "prompt",
    "prompt_price",
    "prompt_per_million",
    "prompt_per_million_tokens",
)
_CACHED_INPUT_KEYS = (
    "cached_input",
    "cached_input_price",
    "cached_input_per_million",
    "cached_input_per_million_tokens",
    "cached_input_yuan_per_million_tokens",
    "cached_input_cache_hit",
    "cached_prompt",
    "cached_prompt_per_million",
    "cached_prompt_per_million_tokens",
    "prompt_cache_hit",
    "prompt_cache_hit_per_million",
    "cache_hit_input",
    "cache_hit_input_per_million",
)
_OUTPUT_KEYS = (
    "output",
    "output_price",
    "output_per_million",
    "output_per_million_tokens",
    "output_yuan_per_million_tokens",
    "completion",
    "completion_price",
    "completion_per_million",
    "completion_per_million_tokens",
)

_CACHED_TOKEN_DETAIL_KEYS = ("cached_tokens", "cache_hit_tokens")
_CACHED_TOKEN_DIRECT_KEYS = (
    "cached_tokens",
    "cached_input_tokens",
    "input_cached_tokens",
    "prompt_cache_hit_tokens",
    "cache_hit_tokens",
    "prompt_cached_tokens",
)


def normalize_model_name(model_name: Any) -> str:
    """Case/whitespace-insensitive key used for pricing lookup."""

    if not isinstance(model_name, str):
        return ""
    return "".join(model_name.strip().lower().split())


def _to_decimal(value: Any) -> Decimal | None:
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, Decimal):
        parsed = value
    elif isinstance(value, int):
        parsed = Decimal(value)
    elif isinstance(value, float):
        try:
            parsed = Decimal(str(value))
        except (InvalidOperation, ValueError):
            return None
    elif isinstance(value, str):
        text = value.strip()
        if not text:
            return None
        try:
            parsed = Decimal(text)
        except (InvalidOperation, ValueError):
            return None
    else:
        return None
    if not parsed.is_finite():
        return None
    return parsed


def _to_nonnegative_decimal(value: Any) -> Decimal | None:
    parsed = _to_decimal(value)
    if parsed is None or parsed < _ZERO:
        return None
    return parsed


def _to_nonnegative_int(value: Any) -> int | None:
    parsed = _to_nonnegative_decimal(value)
    if parsed is None:
        return None
    try:
        return int(parsed)
    except (OverflowError, ValueError):
        return None


def _round_microcents(value: Decimal) -> int:
    try:
        return int(value.to_integral_value(rounding=ROUND_HALF_UP))
    except (InvalidOperation, ValueError, OverflowError):
        return 0


def _pick_price(entry: Mapping[str, Any], keys: tuple[str, ...]) -> Decimal | object:
    for key in keys:
        if key in entry:
            value = entry[key]
            if value is None:
                continue
            parsed = _to_nonnegative_decimal(value)
            if parsed is None:
                return None
            return parsed
    return _MISSING


def _parse_entry(raw: Any) -> ModelPricing | None:
    if not isinstance(raw, Mapping):
        return None
    input_price = _pick_price(raw, _INPUT_KEYS)
    output_price = _pick_price(raw, _OUTPUT_KEYS)
    if input_price is _MISSING or output_price is _MISSING or input_price is None or output_price is None:
        return None
    cached_raw = _pick_price(raw, _CACHED_INPUT_KEYS)
    if cached_raw is _MISSING or cached_raw is None:
        cached_price = input_price
    else:
        cached_price = cached_raw
    return ModelPricing(
        input_price=input_price,  # type: ignore[arg-type]
        cached_input_price=cached_price,  # type: ignore[arg-type]
        output_price=output_price,  # type: ignore[arg-type]
    )


class PricingTable:
    """Immutable-by-convention model -> pricing lookup."""

    def __init__(self, entries: Mapping[str, ModelPricing] | None = None) -> None:
        self._entries = {normalize_model_name(key): value for key, value in (entries or {}).items()}

    @classmethod
    def defaults(cls) -> "PricingTable":
        return cls(DEFAULT_PRICING)

    @classmethod
    def from_json(cls, raw: str | Mapping[str, Any] | None) -> "PricingTable":
        merged = dict(DEFAULT_PRICING)
        if raw is None:
            return cls(merged)
        if isinstance(raw, str):
            if not raw.strip():
                return cls(merged)
            try:
                parsed_raw = json.loads(raw)
            except (json.JSONDecodeError, TypeError):
                logger.warning("ignoring invalid MODEL_PRICING_JSON: invalid JSON")
                return cls(merged)
        else:
            parsed_raw = raw
        if not isinstance(parsed_raw, Mapping):
            logger.warning("ignoring invalid MODEL_PRICING_JSON: expected object")
            return cls(merged)
        if isinstance(parsed_raw.get("models"), Mapping):
            parsed_raw = parsed_raw["models"]
        for raw_key, raw_entry in parsed_raw.items():
            key = normalize_model_name(raw_key)
            if not key:
                continue
            entry = _parse_entry(raw_entry)
            if entry is None:
                logger.warning("ignoring invalid MODEL_PRICING_JSON entry for model %s", key)
                continue
            merged[key] = entry
        return cls(merged)

    def resolve(self, model_name: Any) -> ModelPricing | None:
        return self._entries.get(normalize_model_name(model_name))


def parse_token_count(value: Any) -> int:
    parsed = _to_nonnegative_int(value)
    return parsed if parsed is not None else 0


def extract_cached_input_tokens(usage: Mapping[str, Any] | None) -> int | None:
    if not isinstance(usage, Mapping):
        return None
    for details_key in ("prompt_tokens_details", "input_tokens_details"):
        details = usage.get(details_key)
        if isinstance(details, Mapping):
            for key in _CACHED_TOKEN_DETAIL_KEYS:
                if key in details:
                    parsed = _to_nonnegative_int(details.get(key))
                    if parsed is not None:
                        return parsed
    for key in _CACHED_TOKEN_DIRECT_KEYS:
        if key in usage:
            parsed = _to_nonnegative_int(usage.get(key))
            if parsed is not None:
                return parsed
    return None


def extract_explicit_cost_microcents(
    usage: Mapping[str, Any] | None,
    document: Mapping[str, Any] | None = None,
) -> int | None:
    candidates: list[Any] = []
    if isinstance(usage, Mapping):
        candidates.append(usage.get("cost_microcents"))
    if isinstance(document, Mapping):
        candidates.append(document.get("cost_microcents"))
    for candidate in candidates:
        parsed = _to_nonnegative_decimal(candidate)
        if parsed is not None:
            return _round_microcents(parsed)
    return None


def calculate_cost_microcents(
    model_name: Any,
    input_tokens: Any,
    output_tokens: Any,
    cached_input_tokens: Any = None,
    *,
    explicit_cost_microcents: Any = None,
    pricing: PricingTable | None = None,
) -> int:
    explicit = _to_nonnegative_decimal(explicit_cost_microcents)
    if explicit is not None:
        return _round_microcents(explicit)
    table = pricing or PricingTable.defaults()
    model_pricing = table.resolve(model_name)
    if model_pricing is None:
        return 0
    input_count = parse_token_count(input_tokens)
    output_count = parse_token_count(output_tokens)
    cached_count = _to_nonnegative_int(cached_input_tokens) or 0
    cached_count = min(cached_count, input_count)
    uncached_count = input_count - cached_count
    total = (
        Decimal(uncached_count) * model_pricing.input_price
        + Decimal(cached_count) * model_pricing.cached_input_price
        + Decimal(output_count) * model_pricing.output_price
    )
    cost = _round_microcents(total)
    return cost if cost >= 0 else 0


__all__ = [
    "DEFAULT_PRICING",
    "ModelPricing",
    "PricingTable",
    "calculate_cost_microcents",
    "extract_cached_input_tokens",
    "extract_explicit_cost_microcents",
    "normalize_model_name",
    "parse_token_count",
]
