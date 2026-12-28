"""Paragraph/heading/sentence recursive chunking with token overlap."""
from __future__ import annotations

import re
from dataclasses import dataclass

from app.rag.text import estimate_tokens, normalize_text

_HEADING_RE = re.compile(r"^#{1,6}\s+.*$", re.M)
_SENTENCE_RE = re.compile(r"[^。！？!?；;.\n]+[。！？!?；;.]?")
_TOKEN_SPAN_RE = re.compile(r"[\u4e00-\u9fff]|[A-Za-z0-9_]+")


@dataclass(frozen=True)
class ChunkDraft:
    text: str
    token_count: int


@dataclass(frozen=True)
class _Span:
    start: int
    end: int
    tokens: int


def _hard_split_span(text: str, start: int, end: int, max_tokens: int) -> list[_Span]:
    spans: list[_Span] = []
    cursor = start
    while cursor < end:
        # Find the largest character boundary whose token estimate fits the budget.
        low = cursor + 1
        high = end
        best = low
        while low <= high:
            mid = (low + high) // 2
            candidate = text[cursor:mid]
            if estimate_tokens(candidate) <= max_tokens or (mid == cursor + 1 and not candidate.strip()):
                best = mid
                low = mid + 1
            else:
                high = mid - 1
        if best <= cursor:
            best = min(end, cursor + 1)
        piece = text[cursor:best]
        if piece.strip():
            spans.append(_Span(cursor, best, estimate_tokens(piece)))
        cursor = best
    return spans


def _split_sentences(text: str, start: int, end: int, max_tokens: int) -> list[_Span]:
    block = text[start:end]
    if estimate_tokens(block) <= max_tokens:
        return [_Span(start, end, estimate_tokens(block))] if block.strip() else []
    spans: list[_Span] = []
    for match in _SENTENCE_RE.finditer(block):
        s_start = start + match.start()
        s_end = start + match.end()
        sentence = text[s_start:s_end]
        if not sentence.strip():
            continue
        if estimate_tokens(sentence) <= max_tokens:
            spans.append(_Span(s_start, s_end, estimate_tokens(sentence)))
        else:
            spans.extend(_hard_split_span(text, s_start, s_end, max_tokens))
    if not spans and block.strip():
        spans.extend(_hard_split_span(text, start, end, max_tokens))
    return spans


def _split_blocks(text: str, max_tokens: int) -> list[_Span]:
    spans: list[_Span] = []
    # Paragraph spans separated by blank lines; headings are split into their own units.
    paragraph_re = re.compile(r"\S(?:[\s\S]*?\S)?(?=\n[ \t]*\n|\Z)")
    for match in paragraph_re.finditer(text):
        p_start, p_end = match.start(), match.end()
        if p_start >= p_end:
            continue
        paragraph = text[p_start:p_end]
        last = 0
        heading_matches = list(_HEADING_RE.finditer(paragraph))
        for heading in heading_matches:
            if heading.start() > last:
                spans.extend(_split_sentences(text, p_start + last, p_start + heading.start(), max_tokens))
            h_start = p_start + heading.start()
            h_end = p_start + heading.end()
            spans.extend(_split_sentences(text, h_start, h_end, max_tokens))
            last = heading.end()
        if last < len(paragraph):
            spans.extend(_split_sentences(text, p_start + last, p_end, max_tokens))
    if not spans and text.strip():
        spans.extend(_split_sentences(text, 0, len(text), max_tokens))
    return [span for span in spans if span.end > span.start and text[span.start:span.end].strip()]


def _tail_with_token_budget(text: str, budget: int) -> str:
    if budget <= 0 or not text.strip():
        return ""
    matches = list(_TOKEN_SPAN_RE.finditer(text))
    if not matches:
        return ""
    selected = matches[-budget:]
    return text[selected[0].start():].strip()


def chunk_text(content: str, max_tokens: int, overlap_tokens: int) -> list[ChunkDraft]:
    """Split content into bounded chunks, preserving paragraph/heading boundaries."""
    if max_tokens <= 0:
        raise ValueError("max_tokens must be positive")
    if overlap_tokens < 0:
        raise ValueError("overlap_tokens must not be negative")
    text = normalize_text(content)
    if not text:
        return []
    effective_overlap = min(int(overlap_tokens), max(0, int(max_tokens) - 1))
    units = _split_blocks(text, int(max_tokens))
    if not units:
        return []

    drafts: list[ChunkDraft] = []
    prefix = ""
    i = 0
    n = len(units)
    while i < n:
        parts: list[str] = []
        total = 0
        if prefix:
            parts.append(prefix)
            total = estimate_tokens(prefix)
        j = i
        while j < n:
            unit = units[j]
            unit_text = text[unit.start:unit.end].strip()
            if not unit_text:
                j += 1
                continue
            if j > i and total + unit.tokens > int(max_tokens):
                break
            if j == i and prefix and total + unit.tokens > int(max_tokens):
                # Trim overlap prefix to the remaining budget instead of dropping it entirely.
                remaining = int(max_tokens) - unit.tokens
                if remaining > 0:
                    prefix = _tail_with_token_budget(prefix, remaining)
                    parts = [prefix] if prefix else []
                    total = estimate_tokens(prefix) if prefix else 0
                else:
                    parts = []
                    prefix = ""
                    total = 0
            parts.append(unit_text)
            total += unit.tokens
            j += 1
            if total >= int(max_tokens):
                break
        if not parts:
            if j < n:
                j += 1
            else:
                break
        else:
            combined = "\n".join(parts).strip()
            if combined:
                drafts.append(ChunkDraft(text=combined, token_count=estimate_tokens(combined)))
        if j >= n:
            break
        if effective_overlap > 0:
            last_text = drafts[-1].text if drafts else ""
            prefix = _tail_with_token_budget(last_text, effective_overlap)
        else:
            prefix = ""
        i = max(j, i + 1)
    return drafts


__all__ = ["ChunkDraft", "chunk_text"]
