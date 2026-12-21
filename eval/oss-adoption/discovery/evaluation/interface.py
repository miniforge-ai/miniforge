# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Read-only metrics over product judgments and factory receipts."""
from __future__ import annotations

from collections import Counter

from .receipts import Record
from .receipts import comparison


# Layer 0
def rate(successes: int, total: int) -> Record:
    return {"count": successes, "total": total, "rate": successes / total if total else None}


# Layer 1
def _outcomes(attempts: list[Record]) -> Record:
    reviewed = [r for r in attempts if r.get("factory_review_passed") is True
                and r.get("head_commit") and r.get("pr_number")]
    comparisons = Counter(comparison(r) for r in reviewed)
    adopted = [r for r in reviewed if r["status"] == "adopted" and r.get("merge_commit")
               and r.get("adoption_head") == r["head_commit"] and comparison(r) == "improved"]
    return {"attempts": len(attempts), "distinct_cards": len({r["card_key"] for r in attempts}),
            "statuses": dict(Counter(r["status"] for r in attempts)),
            "reviewed_pr_per_attempt": rate(len(reviewed), len(attempts)),
            "unmeasured_attempts": len(attempts) - len(reviewed) + comparisons["unmeasured"],
            "improved_per_comparison": rate(comparisons["improved"], len(reviewed) - comparisons["unmeasured"]),
            "adopted_per_attempt": rate(len(adopted), len(attempts))}


# Layer 2
def evaluate(catalog: Record, packet: Record, ledger: Record, audits: list[Record]) -> Record:
    """Use only matching source and target revisions for recommendation quality."""
    target = packet.get("commit")
    cards = {c["key"]: c.get("commit") for c in catalog["cards"]}
    fresh = {r["id"]: r for r in packet["assessments"] if target and r.get("target_commit") == target
             and r.get("stale") is False and cards.get(r["id"]) and r.get("source_commit") == cards[r["id"]]}
    ranked = {k for k in packet.get("review_ids", []) if k in fresh and fresh[k].get("disposition") == "review"}
    labels = {}
    for audit in audits:
        key = audit["card_key"]
        if key in ranked and audit["target_commit"] == target and audit["source_commit"] == cards[key]:
            if key in labels or audit["label"] not in {"gap", "existing", "uncertain"} or not audit["evidence"].strip():
                raise ValueError("Invalid or duplicate capability audit")
            labels[key] = audit
    counts = Counter(a["label"] for a in labels.values())
    decided = counts["gap"] + counts["existing"]
    return {"schema_version": 1, "target_commit": target, "cards": len(cards), "fresh": len(fresh),
            "model_categories": dict(Counter(r.get("category", "unknown") for r in fresh.values())),
            "ranked": len(ranked), "audits": list(labels.values()),
            "resolved_per_ranked": rate(decided, len(ranked)), "gap_per_resolved": rate(counts["gap"], decided),
            "lifetime": _outcomes(ledger["attempts"])}
