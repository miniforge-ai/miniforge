# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Validate paired regression receipts against the recorded revisions."""
from __future__ import annotations

import re
from typing import Any

Record = dict[str, Any]


# Layer 0
def _counts(row: Record, variant: str, commit: str | None) -> Record | None:
    experiment = row.get("experiment")
    receipt = experiment.get(variant) if isinstance(experiment, dict) else None
    if not isinstance(receipt, dict) or not isinstance(receipt.get("counts"), dict):
        return None
    counts: Record = receipt["counts"]
    digest = receipt.get("test_digest")
    if (type(receipt.get("schema_version")) is int and receipt["schema_version"] == 1
            and receipt.get("variant") == variant
            and row.get("id") and receipt.get("attempt_id") == row["id"]
            and commit and receipt.get("observed_commit") == commit
            and all(receipt.get(k) == row.get(k) for k in ("baseline_commit", "head_commit"))
            and isinstance(digest, str) and re.fullmatch("[0-9a-f]{64}", digest)
            and type(receipt.get("exit")) is int and counts.get("error") == 0
            and all(type(counts.get(k)) is int and counts[k] >= 0 for k in ("test", "pass", "fail", "error"))
            and counts["test"] > 0
            and receipt["exit"] == (1 if counts["fail"] else 0)):
        return counts
    return None


# Layer 1
def comparison(row: Record) -> str:
    before = _counts(row, "baseline", row.get("baseline_commit"))
    after = _counts(row, "candidate", row.get("head_commit"))
    if not before or not after or row["baseline_commit"] == row["head_commit"]:
        return "unmeasured"
    baseline, candidate = row["experiment"]["baseline"], row["experiment"]["candidate"]
    if (baseline["test_digest"] != candidate["test_digest"] or before["test"] != after["test"]
            or before["fail"] + before["pass"] != after["fail"] + after["pass"]):
        return "unmeasured"
    if (row.get("experiment_passed") is True and baseline["exit"] == 1 and before["fail"]
            and candidate["exit"] == 0 and not after["fail"]):
        return "improved"
    return "no_recorded_improvement"
