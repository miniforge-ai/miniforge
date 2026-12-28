# Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
from __future__ import annotations

import hashlib
import json
import secrets
from collections.abc import Iterator
from contextlib import closing, contextmanager
from http.client import HTTPConnection
from pathlib import Path
from socket import socket
from threading import Thread
from uuid import uuid4

import pytest

from fixture import endpoint


@contextmanager
def serving(digest: str, storage: Path | int) -> Iterator[int]:
    with endpoint(0, digest, storage) as server:
        worker = Thread(target=server.serve_forever, args=(0.01,))
        worker.start()
        try:
            yield int(server.server_address[1])
        finally:
            server.shutdown()
            worker.join(timeout=5)
            assert not worker.is_alive()


@pytest.fixture
def pair(tmp_path: Path) -> Iterator[tuple[int, int, str]]:
    key = secrets.token_hex(32)
    digest = hashlib.sha256(key.encode()).hexdigest()
    with serving(digest, tmp_path / "db") as db, serving(digest, db) as api:
        yield api, db, key


def send(port: int, path: str, body: bytes) -> tuple[int, dict[str, object]]:
    with closing(HTTPConnection("127.0.0.1", port, timeout=6)) as client:
        client.request("POST", path, body=body)
        response = client.getresponse()
        return response.status, json.loads(response.read())


@pytest.fixture
def seed() -> dict[str, object]:
    return {
        "tenant": str(uuid4()),
        "environment": str(uuid4()),
        "fingerprint": "b" * 64,
        "customers": [{"id": 1, "name": "Example"}],
        "orders": [{"id": 100, "customer": 1, "due": "2025-12-31T00:00:00Z", "paid": False}],
    }


def test_reject_invalid_requests(pair: tuple[int, int, str], seed: dict[str, object]) -> None:
    api, db, _ = pair
    for port in (api, db):
        assert send(
            port, "/seed", json.dumps(dict(seed, proof=secrets.token_hex(32))).encode()
        ) == (
            403,
            {},
        )
        assert send(port, "/seed", b'{"proof":"x","proof":"y"}') == (400, {})
        assert send(port, "/read", b"x" * 8193) == (400, {})


def test_private_pair(pair: tuple[int, int, str], seed: dict[str, object]) -> None:
    api, _, key = pair
    challenge = str(uuid4())
    assert send(api, "/seed", json.dumps(dict(seed, proof=key)).encode()) == (
        200,
        {"revision": 1},
    )
    request = json.dumps({"proof": key, "challenge": challenge}).encode()
    assert send(api, "/read", request) == (
        200,
        {
            "tenant": seed["tenant"],
            "environment": seed["environment"],
            "challenge": challenge,
            "revision": 1,
            "orders": [{"order": 100, "customer": "Example", "due": "2025-12-31T00:00:00Z"}],
        },
    )


def test_unavailable_database() -> None:
    key = secrets.token_hex(32)
    digest = hashlib.sha256(key.encode()).hexdigest()
    with socket() as unavailable:
        unavailable.bind(("127.0.0.1", 0))
        unavailable.listen(1)
        unavailable.settimeout(2)
        worker = Thread(target=lambda: unavailable.accept()[0].close())
        worker.start()
        with serving(digest, unavailable.getsockname()[1]) as api:
            data = json.dumps({"proof": key, "challenge": str(uuid4())}).encode()
            assert send(api, "/read", data) == (503, {})
        worker.join(timeout=3)
        assert not worker.is_alive()
