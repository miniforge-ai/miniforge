# Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
"""Standalone synthetic application for the two-service Sandbox example."""

from __future__ import annotations

import re
import sqlite3
from contextlib import closing
from datetime import datetime
from pathlib import Path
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
