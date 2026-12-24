"""Compatibility entrypoint.

T01 used ``main:app``; T03 keeps this shim while the implementation lives in
``app.main:app`` and ``app.factory.create_app``.
"""
from __future__ import annotations

from app.main import app

__all__ = ["app"]
