# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Persistent identities, product judgments, and review choices as values."""
from __future__ import annotations

import hashlib


def identities(previous: dict) -> dict:
    return {(card["repo"].lower(), alias): card["key"] for card in previous.get("cards", [])
            for alias in card.get("source_ids", [card["source_id"]])}


def unmatched(previous: dict, incoming: dict) -> list[dict]:
    known = identities(previous)
    repos = {card["repo"].lower() for card in previous.get("cards", [])}
    return [card for card in incoming["cards"] if card["repo"].lower() in repos and (card["repo"].lower(), card["id"]) not in known]


def merge_catalog(previous: dict, incoming: dict, now: str, matches: dict | None = None) -> dict:
    entries = {card["key"]: card for card in previous.get("cards", [])}
    known = identities(previous)
    matched = matches or {}
    used = set()
    for original in incoming["cards"]:
        card = dict(original)
        alias = card["id"]
        if matched.get(alias) and known.get((card["repo"].lower(), alias)) not in (None, matched[alias]):
            raise ValueError("Identity match conflicts with saved alias ownership")
        key = matched.get(alias) or known.get((card["repo"].lower(), alias))
        if key and (key not in entries or entries[key]["repo"].lower() != card["repo"].lower()):
            raise ValueError("An identity match must reference the same source repository")
        key = key or hashlib.sha256((card["repo"].lower() + "\n" + alias).encode()).hexdigest()[:24]
        if key in used:
            raise ValueError("Two incoming mechanisms cannot overwrite one identity")
        used.add(key)
        old = entries.get(key, {})
        card.update(source_id=old.get("source_id", alias), key=key, id=key,
                    source_ids=sorted(set(old.get("source_ids", [old.get("source_id", alias)])) | {alias}),
                    first_seen=old.get("first_seen", now), last_seen=now)
        entries[key] = card
    return {"schema_version": 1, "cards": list(entries.values())}


def merge_assessments(previous: dict, incoming: dict, cards: list[dict], now: str) -> dict:
    snapshots = {card["id"]: card["commit"] for card in cards}
    rows = {}
    for row in previous.get("assessments", []):
        if row["id"] in snapshots:
            rows[row["id"]] = dict(row, target_commit=row.get("target_commit", previous.get("commit")),
                                   scope=row.get("scope", previous.get("scope")),
                                   inspected_files=row.get("inspected_files", previous.get("inspected_files", [])),
                                   previous_disposition=row.get("previous_disposition", row["disposition"]),
                                   disposition="defer", priority=0, stale=True)
    for row in incoming.get("assessments", []):
        source_commit = row.get("source_commit")
        target_commit = row.get("target_commit", incoming["commit"])
        stale = source_commit != snapshots[row["id"]] or target_commit != incoming["commit"]
        updated = dict(row, target_commit=target_commit, source_commit=source_commit,
                       scope=row.get("scope", incoming.get("scope")),
                       inspected_files=row.get("inspected_files", incoming.get("inspected_files", [])),
                       assessed_at=row.get("assessed_at", now), stale=stale)
        if stale:
            updated.update(previous_disposition=row["disposition"], disposition="defer", priority=0)
        rows[row["id"]] = updated
    active = sorted((rows[row["id"]] for row in incoming.get("assessments", [])
                     if rows[row["id"]]["disposition"] == "review"),
                    key=lambda row: row["priority"])
    if len(active) > 5:
        raise ValueError("The active product review queue is limited to five cards")
    return {**incoming, "assessments": list(rows.values()), "review_ids": [row["id"] for row in active]}


def decide(cards: list[dict], decisions: dict, key: str, decision: str, reason: str, now: str) -> dict:
    if key not in {card["key"] for card in cards}:
        raise ValueError("Decision references an unknown card key")
    if decision not in ("adopt", "table", "reopen") or not reason.strip():
        raise ValueError("Decision needs adopt/table/reopen and a reason or revisit condition")
    result = dict(decisions)
    if decision == "reopen":
        result.pop(key, None)
    else:
        result[key] = {"decision": decision, "reason": reason, "at": now}
    return result
