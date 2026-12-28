# Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
from __future__ import annotations

from pathlib import Path
from uuid import uuid4

import pytest

from fixture import transact


@pytest.fixture
def seed() -> dict[str, object]:
    return {
        "environment": str(uuid4()),
        "tenant": str(uuid4()),
        "fingerprint": "a" * 64,
        "customers": [{"id": 1, "name": "Example"}],
        "orders": [{"id": 4281, "customer": 1, "due": "2025-12-31T00:00:00Z", "paid": False}],
    }


def test_reopened_store(tmp_path: Path, seed: dict[str, object]) -> None:
    store = tmp_path / "orders"
    challenge = str(uuid4())
    read: dict[str, object] = {"challenge": challenge}
    assert transact(store, "/read", read)[0] == 409
    assert transact(store, "/seed", seed) == (200, {"revision": 1})
    assert transact(store, "/seed", seed)[0] == 409
    expected = {
        "tenant": seed["tenant"],
        "environment": seed["environment"],
        "challenge": challenge,
        "revision": 1,
        "orders": [{"order": 4281, "customer": "Example", "due": "2025-12-31T00:00:00Z"}],
    }
    assert transact(store, "/read", read) == (200, expected)
    assert transact(store, "/pay", {"revision": 1, "order": 4281}) == (200, {"revision": 2})
    assert transact(store, "/reset", {"revision": 1})[0] == 409
    assert transact(store, "/read", read) == (200, dict(expected, orders=[], revision=2))
    assert transact(store, "/reset", {"revision": 2}) == (200, {"revision": 3})
    assert transact(store, "/read", read) == (200, dict(expected, revision=3))


@pytest.mark.parametrize("foreign", [True, 999])
def test_rollback(tmp_path: Path, seed: dict[str, object], foreign: object) -> None:
    store = tmp_path / "orders"
    bad = {"id": 4281, "customer": foreign, "due": "2025-12-31T00:00:00Z", "paid": False}
    assert transact(store, "/seed", dict(seed, orders=[bad]))[0] != 200
    assert transact(store, "/read", {"challenge": str(uuid4())})[0] == 409
    assert transact(store, "/seed", seed)[0] == 200
    assert transact(store, "/reset", {"revision": True})[0] != 200
    assert transact(store, "/reset", {"revision": 1, "orders": []})[0] != 200
    assert transact(store, "/pay", {"revision": 1, "order": 999})[0] == 409


def test_synthetic_rows_only(tmp_path: Path, seed: dict[str, object]) -> None:
    store = tmp_path / "orders"
    bad = {"id": 1, "customer": 1, "due": "arbitrary data", "paid": False}
    assert transact(store, "/seed", dict(seed, orders=[bad]))[0] != 200
    assert transact(store, "/seed", dict(seed, customers=[], orders=[]))[0] == 200
    assert transact(store, "/read", {"challenge": str(uuid4())})[1]["orders"] == []
