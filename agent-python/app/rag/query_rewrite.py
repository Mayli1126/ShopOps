"""Lightweight deterministic query normalization and synonym expansion."""
from __future__ import annotations

import re
import unicodedata

from app.rag.text import tokenize

# Small domain synonym map; no external network/model dependency.
_SYNONYMS: dict[str, tuple[str, ...]] = {
    "退款": ("退货", "售后", "退款"),
    "退货": ("退款", "退货", "售后"),
    "物流": ("快递", "配送", "物流"),
    "快递": ("物流", "配送"),
    "库存": ("存货", "可售库存"),
    "秒杀": ("限时抢购",),
    "优惠券": ("券", "优惠券"),
    "审批": ("审核", "审批"),
    "支付": ("付款", "支付"),
    "地址": ("收货地址", "地址"),
}


def normalize_query(query: str) -> str:
    normalized = unicodedata.normalize("NFKC", query or "")
    normalized = re.sub(r"\s+", " ", normalized).strip()
    return normalized


def rewrite_query(query: str, *, enabled: bool = True, max_expansions: int = 6) -> str:
    """Normalize and optionally append deterministic domain synonyms."""
    normalized = normalize_query(query)
    if not normalized or not enabled:
        return normalized
    extras: list[str] = []
    seen: set[str] = set()
    tokens = tokenize(normalized)
    for token in tokens:
        for term in _SYNONYMS.get(token, ()):  # exact token match
            if term not in seen and term not in normalized:
                seen.add(term)
                extras.append(term)
        if len(extras) >= max_expansions:
            break
    if not extras:
        return normalized
    return f"{normalized} {' '.join(extras[:max_expansions])}"
