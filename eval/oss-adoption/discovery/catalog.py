# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Scheduled application loop with durable public and product-owned outputs."""
from __future__ import annotations

import argparse
from datetime import datetime
from datetime import timezone
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil

from assessment import assess
from collect import write_json
from intake import shortlist
from portal import render
from scout import Model
from scout import run


def read(path: Path, default: dict) -> dict:
    return json.loads(path.read_text()) if path.exists() else default


def merge_catalog(previous: dict, incoming: dict, now: str) -> dict:
    entries = {card["key"]: card for card in previous.get("cards", [])}
    for original in incoming["cards"]:
        card = dict(original)
        card["source_id"] = card["id"]
        card["key"] = hashlib.sha256((card["repo"] + "\n" + card["id"]).encode()).hexdigest()[:24]
        card["id"] = card["key"]
        card["first_seen"] = entries.get(card["key"], {}).get("first_seen", now)
        card["last_seen"] = now
        entries[card["key"]] = card
    return {"schema_version": 1, "cards": list(entries.values())}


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


def refresh(state: Path, model: str, action: str, key: str, decision: str, reason: str) -> None:
    cache = state / "cache"
    site = state / "site"
    batch = state / "batch"
    for directory in (cache, site, batch):
        directory.mkdir(parents=True, exist_ok=True)
    now = datetime.now(timezone.utc).isoformat(timespec="seconds")
    catalog = read(site / "catalog.json", {"cards": []})
    decisions = read(state / "decisions.json", {})
    receipt = read(site / "receipt.json", {})
    if action == "decide":
        decisions = decide(catalog["cards"], decisions, key, decision, reason, now)
        write_json(state / "decisions.json", decisions)
        packet = read(site / "products/miniforge/assessment.json", {"assessments": []})
    else:
        client = Model(cache, model)
        selection = shortlist(cache, batch)
        run(cache, batch, model, selection, client)
        if not read(batch / "catalog.json", {}).get("cards"):
            raise ValueError("No supported cards extracted; keep the last completed catalog")
        catalog = merge_catalog(catalog, read(batch / "catalog.json", {}), now)
        # Reassess a bounded recent projection. Old cards remain browsable and retrievable.
        candidates = sorted((card for card in catalog["cards"] if card["key"] not in decisions),
                            key=lambda card: card["last_seen"], reverse=True)[:16]
        packet = (assess(cache, site, candidates, client) if candidates else
                  read(site / "products/miniforge/assessment.json", {"assessments": []}))
        old_sources = read(site / "sources.json", {"sources": []})["sources"]
        sources = {(row["repo"], row["commit"]): row for row in old_sources}
        sources.update({(row["repo"], row["commit"]): row for row in read(batch / "sources.json", {})["sources"]})
        write_json(site / "sources.json", {"sources": list(sources.values())})
        shutil.copyfile(batch / "next-intake.json", cache / "intake.json")
        shutil.copyfile(batch / "intake.json", site / "intake.json")
        shutil.copyfile(batch / "rejections.json", site / "rejections.json")
        receipt = {"schema_version": 1, "completed_at": now, "model": model,
                   "new_model_requests": client.calls, "input_bytes": client.input_bytes,
                   "cards": len(catalog["cards"]), "assessed": len(candidates),
                   "rejected_cards": len(read(batch / "rejections.json", {})["rejections"]),
                   "target_commit": packet.get("commit"), "citation_validation": "passed",
                   "run_url": os.environ.get("OSS_RUN_URL", "https://github.com/miniforge-ai/miniforge/actions"),
                   "scope": "Public OSS catalog and separate public Miniforge adapter; no local/private input"}
        write_json(site / "catalog.json", catalog)
        write_json(site / "receipt.json", receipt)
        archive = state / "history" / os.environ["OSS_DISCOVERY_RUN"]
        archive.mkdir(parents=True, exist_ok=True)
        for name in ("catalog.json", "sources.json", "receipt.json", "rejections.json"):
            shutil.copyfile(site / name, archive / name)
        shutil.copyfile(site / "products/miniforge/assessment.json", archive / "miniforge-assessment.json")
    render(site, catalog, packet, receipt, decisions)
    print(f"Catalog published locally: {len(catalog['cards'])} cards; action={action}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("state", type=Path)
    parser.add_argument("--action", choices=["refresh", "decide"], default="refresh")
    args = parser.parse_args()
    args.state.mkdir(parents=True, exist_ok=True)
    os.environ.setdefault("OSS_DISCOVERY_RUN", os.urandom(8).hex())
    with (args.state / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        refresh(args.state, os.environ.get("OSS_DISCOVERY_MODEL", "openai/gpt-6.1-terra"), args.action,
                os.environ.get("OSS_CARD_KEY", ""), os.environ.get("OSS_DECISION", ""),
                os.environ.get("OSS_REASON", ""))
