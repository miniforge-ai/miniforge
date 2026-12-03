# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Scheduled application loop with durable public and product-owned outputs."""
from __future__ import annotations

import argparse
from datetime import datetime
from datetime import timezone
import fcntl
import json
import os
from pathlib import Path
import shutil

from assessment import assess
from collect import write_json
from intake import shortlist
from portal import render
from registry import decide
from registry import merge_assessments
from registry import merge_catalog
from registry import unmatched
from scout import Model
from scout import TEXT
from scout import obj
from scout import run


def read(path: Path, default: dict) -> dict:
    return json.loads(path.read_text()) if path.exists() else default


def reconcile(previous: dict, incoming: dict, client: Model) -> dict:
    candidates = unmatched(previous, incoming)
    if not candidates:
        return {}
    repos = {card["repo"] for card in candidates}
    prior = []
    for repo in sorted(repos):
        watched = sorted((card for card in previous["cards"] if card["repo"] == repo),
                         key=lambda card: card["last_seen"], reverse=True)[:8]
        prior.extend({key: card[key] for key in ("key", "repo", "title", "mechanism")} for card in watched)
    projection = [{key: card[key] for key in ("id", "repo", "title", "mechanism")} for card in candidates]
    schema = obj(matches={"type": "array", "maxItems": 16,
                          "items": obj(id=TEXT, existing_key=TEXT, reason=TEXT)})
    result = client.ask("Reconcile incoming mechanisms with persisted identities from the SAME source repository. "
                        "Match only the same concrete mechanism across a revision or naming change. A shared topic "
                        "is insufficient. Use an empty existing_key for a distinct or uncertain mechanism. "
                        "Return exactly one row per incoming ID and never assign one old key to multiple rows.",
                        {"incoming": projection, "previous": prior}, schema)["matches"]
    if len(result) != len(candidates) or {row["id"] for row in result} != {card["id"] for card in candidates}:
        raise ValueError("Identity reconciliation must cover each incoming mechanism exactly once")
    allowed = {card["key"]: card["repo"] for card in prior}
    owners = {card["id"]: card["repo"] for card in candidates}
    for row in result:
        if row["existing_key"] and allowed.get(row["existing_key"]) != owners[row["id"]]:
            raise ValueError("Identity reconciliation referenced an invalid source identity")
    return {row["id"]: row["existing_key"] for row in result if row["existing_key"]}


def refresh(state: Path, model: str, action: str, key: str, decision: str, reason: str) -> None:
    cache = state / "cache"
    site = state / "site"
    batch = state / "batch"
    for directory in (cache, site, batch, site / "products" / "miniforge"):
        directory.mkdir(parents=True, exist_ok=True)
    now = datetime.now(timezone.utc).isoformat(timespec="seconds")
    catalog = read(site / "catalog.json", {"schema_version": 1, "cards": []})
    if catalog.get("schema_version") != 1 or any(not {"id", "key", "source_id"} <= card.keys() or card["key"] != card["id"]
                                                for card in catalog["cards"]):
        raise ValueError("Catalog state needs registry schema_version 1; unversioned source captures are incoming data, not persisted state")
    decisions = read(state / "decisions.json", {})
    receipt = read(site / "receipt.json", {})
    prior_packet = read(site / "products/miniforge/assessment.json", {
        "target": "miniforge-ai/miniforge", "commit": None, "assessments": [], "inspected_files": [],
        "scope": "No candidates; product snapshot has not been assessed"})
    if action == "decide":
        decisions = decide(catalog["cards"], decisions, key, decision, reason, now)
        write_json(state / "decisions.json", decisions)
        packet = prior_packet
    else:
        client = Model(cache, model)
        selection = shortlist(cache, batch)
        run(cache, batch, model, selection, client)
        incoming = read(batch / "catalog.json", {})
        matches = reconcile(catalog, incoming, client)
        catalog = merge_catalog(catalog, incoming, now, matches)
        # Reassess a bounded recent projection. Old cards remain browsable and retrievable.
        candidates = sorted((card for card in catalog["cards"] if card["key"] not in decisions),
                            key=lambda card: card["last_seen"], reverse=True)[:16]
        latest = assess(cache, site, candidates, client) if candidates else {**prior_packet, "assessments": []}
        packet = merge_assessments(prior_packet, latest, catalog["cards"], now)
        write_json(site / "products/miniforge/assessment.json", packet)
        old_sources = read(site / "sources.json", {"sources": []})["sources"]
        sources = {(row["repo"], row["commit"]): row for row in old_sources}
        sources.update({(row["repo"], row["commit"]): row for row in read(batch / "sources.json", {})["sources"]})
        write_json(site / "sources.json", {"sources": list(sources.values())})
        shutil.copyfile(batch / "intake.json", site / "intake.json")
        shutil.copyfile(batch / "rejections.json", site / "rejections.json")
        receipt = {"schema_version": 1, "started_at": now,
                   "completed_at": datetime.now(timezone.utc).isoformat(timespec="seconds"), "model": model,
                   "new_model_requests": client.calls, "input_bytes": client.input_bytes,
                   "cards": len(catalog["cards"]), "assessed": len(candidates),
                   "rejected_cards": len(read(batch / "rejections.json", {})["rejections"]),
                   "reconciled_cards": len(matches),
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
    if action == "refresh":
        write_json(cache / "intake.json", read(batch / "next-intake.json", {}))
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
