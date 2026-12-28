from __future__ import annotations

import pytest

from app.rag.chunking import chunk_text
from app.rag.text import estimate_tokens, tokenize


def test_chunk_text_preserves_headings_paragraphs_and_token_bounds() -> None:
    text = "# 标题\n\n第一段第一句。第一段第二句。第一段第三句。\n\n第二段第一句。第二段第二句。"
    chunks = chunk_text(text, max_tokens=20, overlap_tokens=5)
    assert len(chunks) >= 2
    assert chunks[0].text.startswith("# 标题")
    assert all(0 < chunk.token_count <= 20 for chunk in chunks)
    assert all(chunk.token_count == estimate_tokens(chunk.text) for chunk in chunks)
    joined = "\n".join(chunk.text for chunk in chunks)
    for sentence in ("第一段第一句。", "第一段第三句。", "第二段第二句。"):
        assert sentence in joined


def test_chunk_text_overlap_between_adjacent_chunks() -> None:
    sentence = "订单支付超时后系统会自动取消并释放库存预占。"
    text = "\n\n".join([sentence * 1, "退款申请需要校验订单状态和可退金额。", "物流停滞超过阈值需要转入异常处理。"])
    chunks = chunk_text(text, max_tokens=24, overlap_tokens=6)
    assert len(chunks) >= 2
    assert all(chunk.token_count <= 24 for chunk in chunks)
    # At least one adjacent pair shares an overlap substring.
    overlap_found = False
    for first, second in zip(chunks, chunks[1:], strict=False):
        first_lines = [line for line in first.text.splitlines() if line.strip()]
        if not first_lines:
            continue
        tail_tokens = tokenize(first_lines[-1])[-3:]
        if tail_tokens and all(token in second.text for token in tail_tokens):
            overlap_found = True
            break
    assert overlap_found


def test_chunk_text_hard_splits_long_paragraph_without_overlap() -> None:
    long_text = "政策" * 80
    chunks = chunk_text(long_text, max_tokens=16, overlap_tokens=0)
    assert len(chunks) >= 5
    assert all(chunk.token_count <= 16 for chunk in chunks)
    assert all(chunk.text for chunk in chunks)


def test_chunk_text_empty_or_invalid_config() -> None:
    assert chunk_text("   \n\n ", 100, 10) == []
    with pytest.raises(ValueError):
        chunk_text("内容", 0, 0)
    with pytest.raises(ValueError):
        chunk_text("内容", 10, -1)
