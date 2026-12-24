from __future__ import annotations

import json
from pathlib import Path

from app.core.error_codes import ERROR_DESCRIPTIONS, ERROR_HTTP_STATUS, ErrorCode

REPO_ROOT = Path(__file__).resolve().parents[2]


def test_embedded_error_catalog_matches_frozen_contract() -> None:
    spec = json.loads((REPO_ROOT / "specs" / "errors" / "error-codes.json").read_text(encoding="utf-8"))
    expected_status = {
        code["code"]: code["http_status"][0]
        for code in spec["codes"]
    }
    expected_descriptions = {code["code"]: code["description"] for code in spec["codes"]}
    assert {code.value for code in ErrorCode} == set(expected_status)
    assert ERROR_HTTP_STATUS == expected_status
    assert ERROR_DESCRIPTIONS == expected_descriptions
    assert len(ErrorCode) == 62
