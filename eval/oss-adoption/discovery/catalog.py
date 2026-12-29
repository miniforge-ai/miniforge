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
from typing import Any

from assessment import assess
from collect import write_json
from evaluation.interface import evaluate
from intake import shortlist
from portal import render
from portal import project_implementations
from registry import decide
from registry import merge_assessments
from registry import merge_catalog
from registry import unmatched
from scout import Model
from scout import TEXT
from scout import obj
from scout import run

ASSESSMENT_LIMIT = 16


def assessment_cards(cards: list[dict[str, Any]], decisions: dict[str, Any], focus: str) -> list[dict[str, Any]]:
    """Reserve inspection capacity only. The model still evaluates every candidate."""
    available = sorted((card for card in cards if card["key"] not in decisions),
                       key=lambda card: card["last_seen"], reverse=True)
    recent = available[:ASSESSMENT_LIMIT]
    if focus:
        matches = [card for card in available if card["key"] == focus]
        if len(matches) != 1:
            raise ValueError("Inspection focus must identify one undecided catalog card")
        if matches[0] not in recent:
            recent[-1] = matches[0]
    return recent


def read(path: Path, default: dict[str, Any]) -> dict[str, Any]:
    return json.loads(path.read_text()) if path.exists() else default


def reconcile(previous: dict[str, Any], incoming: dict[str, Any], client: Model) -> dict[str, str]:
    candidates = unmatched(previous, incoming)
    if not candidates:
        return {}
    repos = {card["repo"].lower() for card in candidates}
    prior: list[dict[str, str]] = []
    for repo in sorted(repos):
        watched = sorted((card for card in previous["cards"] if card["repo"].lower() == repo),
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
    allowed = {card["key"]: card["repo"].lower() for card in prior}
    owners = {card["id"]: card["repo"].lower() for card in candidates}
    for row in result:
        if row["existing_key"] and allowed.get(row["existing_key"]) != owners[row["id"]]:
            raise ValueError("Identity reconciliation referenced an invalid source identity")
    return {row["id"]: row["existing_key"] for row in result if row["existing_key"]}


def recover(destination: Path) -> Path:
    backup = destination.with_name(destination.name + ".previous")
    if backup.exists() and not destination.exists():
        backup.rename(destination)
    elif backup.exists():
        shutil.rmtree(backup)
    return backup


def promote(staged: Path, destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    backup = recover(destination)
    if destination.exists():
        destination.rename(backup)
    try:
        staged.rename(destination)
    except OSError:
        if backup.exists():
            backup.rename(destination)
        raise
    shutil.rmtree(backup, ignore_errors=True)


def refresh(state: Path, model: str, action: str, key: str, decision: str, reason: str) -> None:
    cache, published, batch = state / "cache", state / "site", state / "batch"
    recover(published)
    for directory in (cache, batch):
        directory.mkdir(parents=True, exist_ok=True)
    now = datetime.now(timezone.utc).isoformat(timespec="seconds")
    catalog = read(published / "catalog.json", {"schema_version": 1, "cards": []})
    if catalog.get("schema_version") != 1 or any(not {"id", "key", "source_id"} <= card.keys() or card["key"] != card["id"]
                                                for card in catalog["cards"]):
        raise ValueError("Catalog state needs registry schema_version 1; unversioned source captures are incoming data, not persisted state")
    decisions = read(published / "products/miniforge/decisions.json", {})
    receipt = read(published / "receipt.json", {})
    implementations = project_implementations(read(state / "products/miniforge/implementations.json", {"schema_version": 1, "attempts": []}))
    prior_packet = read(published / "products/miniforge/assessment.json", {
        "target": "miniforge-ai/miniforge", "commit": None, "assessments": [], "inspected_files": [],
        "scope": "No candidates; product snapshot has not been assessed"})
    site = batch / "site"
    shutil.rmtree(site, ignore_errors=True)
    (site / "products/miniforge").mkdir(parents=True)
    defaults: dict[str, dict[str, Any]] = {"sources.json": {"sources": []}, "intake.json": {},
                                          "rejections.json": {"rejections": []}}
    artifacts = {name: read(published / name, default) for name, default in defaults.items()}
    if action in {"decide", "project"}:
        if action == "decide":
            decisions = decide(catalog["cards"], decisions, key, decision, reason, now)
        packet = prior_packet
    else:
        if key:
            assessment_cards(catalog["cards"], decisions, key)
        client = Model(cache, model)
        selection = shortlist(cache, batch)
        run(cache, batch, model, selection, client)
        incoming = read(batch / "catalog.json", {})
        matches = reconcile(catalog, incoming, client)
        catalog = merge_catalog(catalog, incoming, now, matches)
        # Reassess a bounded recent projection. Old cards remain browsable and retrievable.
        candidates = assessment_cards(catalog["cards"], decisions, key)
        latest = (assess(cache, site, candidates, client, implementations, focus=key,
                         target_sha=os.environ.get("OSS_DISCOVERY_TARGET"))
                  if candidates else {**prior_packet, "assessments": []})
        packet = merge_assessments(prior_packet, latest, catalog["cards"], now)
        sources = {(row["repo"], row["commit"]): row for row in artifacts["sources.json"]["sources"]}
        sources.update({(row["repo"], row["commit"]): row for row in read(batch / "sources.json", {})["sources"]})
        artifacts = {"sources.json": {"sources": list(sources.values())},
                     "intake.json": read(batch / "intake.json", {}),
                     "rejections.json": read(batch / "rejections.json", {})}
        receipt = {"schema_version": 1, "started_at": now,
                   "completed_at": datetime.now(timezone.utc).isoformat(timespec="seconds"), "model": model,
                   "new_model_requests": client.calls, "input_bytes": client.input_bytes,
                   "cards": len(catalog["cards"]), "assessed": len(candidates),
                   "rejected_cards": len(artifacts["rejections.json"]["rejections"]),
                   "reconciled_cards": len(matches),
                   "target_commit": packet.get("commit"), "citation_validation": "passed",
                   "run_url": os.environ.get("OSS_RUN_URL", "https://github.com/miniforge-ai/miniforge/actions"),
                   "scope": "Public OSS catalog and separate public Miniforge adapter; no local/private input"}
    audits = json.loads(Path(__file__).with_name("capability-audits.json").read_text())
    artifacts["products/miniforge/evaluation.json"] = evaluate(catalog, packet, implementations, audits)
    artifacts.update({"catalog.json": catalog, "receipt.json": receipt,
                      "products/miniforge/assessment.json": packet})
    for name, value in artifacts.items():
        write_json(site / name, value)
    render(site, catalog, packet, receipt, decisions, implementations)
    if action == "refresh":
        archive = batch / "archive"
        shutil.rmtree(archive, ignore_errors=True)
        archive.mkdir()
        for name in ("catalog.json", "sources.json", "receipt.json", "rejections.json"):
            shutil.copyfile(site / name, archive / name)
        shutil.copyfile(site / "products/miniforge/assessment.json", archive / "miniforge-assessment.json")
        shutil.copyfile(site / "products/miniforge/evaluation.json", archive / "miniforge-evaluation.json")
        promote(archive, state / "history" / os.environ["OSS_DISCOVERY_RUN"])
    promote(site, published)
    if action == "refresh":
        write_json(cache / "intake.json", read(batch / "next-intake.json", {}))
    print(f"Catalog published locally: {len(catalog['cards'])} cards; action={action}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("state", type=Path)
    parser.add_argument("--action", choices=["refresh", "decide", "project"], default="refresh")
    args = parser.parse_args()
    args.state.mkdir(parents=True, exist_ok=True)
    os.environ.setdefault("OSS_DISCOVERY_RUN", os.urandom(8).hex())
    with (args.state / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        refresh(args.state, os.environ.get("OSS_DISCOVERY_MODEL", "openai/gpt-6.1-terra"), args.action,
                os.environ.get("OSS_CARD_KEY", ""), os.environ.get("OSS_DECISION", ""),
                os.environ.get("OSS_REASON", ""))
