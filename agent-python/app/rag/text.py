"""Deterministic text normalization/tokenization helpers for RAG (jieba)."""
from __future__ import annotations

import logging
import re
import unicodedata

import jieba

jieba.setLogLevel(logging.WARNING)

_TOKEN_SPAN_RE = re.compile(r"[\u4e00-\u9fff]|[A-Za-z0-9_]+")
_TOKEN_FULL_RE = re.compile(r"^[\u4e00-\u9fffA-Za-z0-9_]+$")
_STOPWORDS = frozenset(
    {
        "的", "了", "和", "与", "及", "是", "在", "有", "为", "对", "等", "中",
        "时", "后", "前", "可", "以", "将", "被", "把", "而", "或", "且", "不",
        "没", "吗", "呢", "啊", "吧", "么", "这", "那", "其", "之", "于", "也",
        "都", "就", "还", "很", "更", "最", "请", "问", "个", "些", "哪个",
        "什么", "怎么", "如何", "是否", "能否", "可以", "需要",
    }
)


def normalize_text(text: str) -> str:
    normalized = unicodedata.normalize("NFKC", text or "")
    normalized = normalized.replace("\r\n", "\n").replace("\r", "\n")
    return normalized.strip()


def estimate_tokens(text: str) -> int:
    """Approximate token count: one per CJK character or Latin/number word."""
    return len(_TOKEN_SPAN_RE.findall(unicodedata.normalize("NFKC", text or "")))


def tokenize(text: str) -> list[str]:
    normalized = normalize_text(text).lower()
    if not normalized:
        return []
    tokens: list[str] = []
    for piece in jieba.lcut(normalized, cut_all=False):
        token = piece.strip()
        if token and _TOKEN_FULL_RE.match(token) and token not in _STOPWORDS:
            tokens.append(token)
    return tokens
