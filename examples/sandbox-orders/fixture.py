# Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
"""API surface class 2 for the first-party Sandbox orders driver.

The pinned v1 fixture serves authenticated JSON over private loopback HTTP.
Both roles operate only on synthetic data in a disposable environment.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import sqlite3
import sys
from contextlib import closing
from datetime import datetime
from functools import partial
from http.client import HTTPConnection, HTTPException
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from socket import socket
from uuid import UUID

Body = dict[str, object]
Reply = tuple[int, Body]
HEX = re.compile("[a-f0-9]{64}")
MAX_INTEGER = 9007199254740991
SCHEMA = """
PRAGMA foreign_keys=ON;
CREATE TABLE IF NOT EXISTS scope (
    id INTEGER PRIMARY KEY CHECK(id=1), tenant TEXT, environment TEXT, revision INTEGER
);
CREATE TABLE IF NOT EXISTS customers (id INTEGER PRIMARY KEY, name TEXT);
CREATE TABLE IF NOT EXISTS orders (
    id INTEGER PRIMARY KEY, customer INTEGER REFERENCES customers, due TEXT, paid INTEGER
);
"""


def _uuid(value: object) -> bool:
    return isinstance(value, str) and str(UUID(value)) == value


def _integer(value: object) -> bool:
    return type(value) is int and abs(value) <= MAX_INTEGER


def _timestamp(value: object) -> bool:
    if not isinstance(value, str):
        return False
    match = re.fullmatch(
        r"([+-]?[0-9]{4,10})(-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z)",
        value,
    )
    if not match:
        return False
    # Instant supports years beyond datetime. Gregorian calendars repeat every 400 years.
    year = int(match[1])
    datetime.fromisoformat(str(2000 + year % 400) + match[2])
    return abs(year) <= 1_000_000_000


def _seed(db: sqlite3.Connection, body: Body) -> Reply:
    if set(body) != {"tenant", "environment", "fingerprint", "customers", "orders"}:
        return 400, {}
    tenant, environment = body["tenant"], body["environment"]
    digest = body["fingerprint"]
    if not (
        _uuid(tenant) and _uuid(environment) and isinstance(digest, str) and HEX.fullmatch(digest)
    ):
        return 400, {}
    customers, orders = body["customers"], body["orders"]
    if not isinstance(orders, list) or not isinstance(customers, list):
        return 400, {}
    if len(orders) != len(customers) or len(orders) > 1:
        return 400, {}
    db.execute("INSERT INTO scope VALUES(1,?,?,1)", (tenant, environment))
    if orders:
        customer, order = customers[0], orders[0]
        if not isinstance(customer, dict) or not isinstance(order, dict):
            raise ValueError("Invalid rows")
        if customer != {"id": 1, "name": "Example"} or type(customer["id"]) is not int:
            raise ValueError("Invalid synthetic customer")
        if set(order) != {"id", "customer", "due", "paid"} or order["paid"] is not False:
            raise ValueError("Invalid synthetic order")
        if not (_integer(order["id"]) and _integer(order["customer"]) and _timestamp(order["due"])):
            raise ValueError("Invalid synthetic fields")
        db.execute("INSERT INTO customers VALUES(:id,:name)", customer)
        db.execute("INSERT INTO orders VALUES(:id,:customer,:due,0)", order)
    return 200, {"revision": 1}


def _mutate(db: sqlite3.Connection, action: str, body: Body, revision: int) -> Reply:
    if (
        not _integer(body.get("revision"))
        or body["revision"] != revision
        or revision >= MAX_INTEGER
    ):
        return 409, {}
    if action == "/reset" and set(body) == {"revision"}:
        db.execute("UPDATE orders SET paid=0")
    elif action == "/pay" and set(body) == {"revision", "order"} and _integer(body["order"]):
        changed = db.execute("UPDATE orders SET paid=1 WHERE id=? AND paid=0", (body["order"],))
        if changed.rowcount != 1:
            return 409, {}
    else:
        return 400, {}
    db.execute("UPDATE scope SET revision=revision+1")
    return 200, {"revision": revision + 1}


def _apply(db: sqlite3.Connection, action: str, body: Body) -> Reply:
    if action == "/seed":
        return _seed(db, body)
    scope = db.execute("SELECT tenant, environment, revision FROM scope WHERE id=1").fetchone()
    if scope is None:
        return 409, {}
    tenant, environment, revision = scope
    if action == "/read" and set(body) == {"challenge"} and _uuid(body["challenge"]):
        rows = db.execute(
            "SELECT orders.id, customers.name, due FROM orders "
            "JOIN customers ON customers.id=orders.customer WHERE paid=0"
        )
        return 200, {
            "tenant": tenant,
            "environment": environment,
            "challenge": body["challenge"],
            "revision": revision,
            "orders": [{"order": key, "customer": name, "due": due} for key, name, due in rows],
        }
    return _mutate(db, action, body, revision)


def transact(path: Path, action: str, body: Body) -> Reply:
    """Use one SQLite transaction per authenticated request to the database service."""
    try:
        with closing(sqlite3.connect(path, timeout=1)) as db, db:
            db.executescript(SCHEMA)
            db.execute("BEGIN IMMEDIATE")
            return _apply(db, action, body)
    except (ValueError, sqlite3.IntegrityError):
        return 409, {}
    except sqlite3.Error:
        return 503, {}


LOOPBACK = "127.0.0.1"
DATABASE_PORT = 9090
API_PORT = 8080
BODY_LIMIT = 8192
TIMEOUT = 3


def _unique(pairs: list[tuple[str, object]]) -> Body:
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Repeated field")
    return result


def _forward(port: int, path: str, raw: bytes) -> Reply:
    with closing(HTTPConnection(LOOPBACK, port, timeout=TIMEOUT)) as client:
        client.request("POST", path, body=raw)
        response = client.getresponse()
        data = response.read(BODY_LIMIT + 1)
        if response.status in (400, 403, 409):
            return response.status, {}
        if (
            response.status == 200
            and len(data) <= BODY_LIMIT
            and len(data) == int(response.getheader("Content-Length", "-1"))
        ):
            result = json.loads(data.decode(), object_pairs_hook=_unique)
            if isinstance(result, dict):
                return 200, result
    return 503, {}


class _Handler(BaseHTTPRequestHandler):
    timeout = TIMEOUT

    def __init__(
        self,
        request: socket,
        client_address: tuple[str, int],
        server: HTTPServer,
        *,
        digest: str,
        backend: Path | int,
    ) -> None:
        self.digest = digest
        self.backend = backend
        super().__init__(request, client_address, server)

    def log_message(self, format: str, *args: object) -> None:
        # Keep request lines and credentials out of diagnostics.
        return

    def _receive(self) -> Reply:
        lengths = self.headers.get_all("Content-Length", [])
        if self.path not in ("/seed", "/read", "/pay", "/reset"):
            return 404, {}
        if "Transfer-Encoding" in self.headers or len(lengths) != 1:
            return 400, {}
        if not re.fullmatch("[1-9][0-9]{0,3}", lengths[0]) or int(lengths[0]) > BODY_LIMIT:
            return 400, {}
        size = int(lengths[0])
        raw = self.rfile.read(size)
        if len(raw) != size:
            return 400, {}
        request = json.loads(raw.decode(), object_pairs_hook=_unique)
        if not isinstance(request, dict):
            return 400, {}
        proof = request.pop("proof", None)
        if not isinstance(proof, str) or not HEX.fullmatch(proof):
            return 403, {}
        if not hmac.compare_digest(hashlib.sha256(proof.encode()).hexdigest(), self.digest):
            return 403, {}
        if isinstance(self.backend, Path):
            return transact(self.backend, self.path, request)
        try:
            return _forward(self.backend, self.path, raw)
        except (ValueError, RecursionError):
            return 503, {}

    def do_POST(self) -> None:
        try:
            status, body = self._receive()
        except (ValueError, RecursionError):
            status, body = 400, {}
        except (HTTPException, OSError):
            status, body = 503, {}
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def endpoint(port: int, digest: str, backend: Path | int) -> HTTPServer:
    """Bind the example to loopback. The API forwards to its paired database only."""
    if not HEX.fullmatch(digest):
        raise ValueError("Supply a private per-environment credential digest")

    return HTTPServer((LOOPBACK, port), partial(_Handler, digest=digest, backend=backend))


if __name__ == "__main__":
    if sys.argv[1:] not in (["api"], ["db"]):
        raise SystemExit("Select api or db")
    os.umask(0o077)
    database = sys.argv[1] == "db"
    with endpoint(
        DATABASE_PORT if database else API_PORT,
        os.environ["PROBE_DIGEST"],
        Path("/tmp/orders.sqlite") if database else DATABASE_PORT,
    ) as server:
        server.serve_forever()
