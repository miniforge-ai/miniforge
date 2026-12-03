# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Filter GitHub's metadata index before fetching implementation files."""
from __future__ import annotations

import json
from pathlib import Path
import time
from urllib.parse import urlencode

from collect import ROOT
from collect import fetch
from collect import write_json

QUERIES = ["topic:workflow-engine", "topic:developer-tools", "topic:etl", "topic:ai-agents"]


def eligible(row: dict) -> bool:
    return (not any(row.get(key) for key in ("private", "fork", "archived", "disabled"))
            and (row.get("license") or {}).get("spdx_id") in ("MIT", "Apache-2.0"))


def shortlist(cache: Path, output: Path) -> Path:
    ledger_path = cache / "intake.json"
    ledger = json.loads(ledger_path.read_text()) if ledger_path.exists() else {"round": 0, "visits": {}}
    seeds = json.loads((ROOT / "selection.json").read_text())
    visits = ledger["visits"]
    names = {repo.lower(): repo for repo in visits}
    for seed in seeds:
        names.setdefault(seed["repo"].lower(), seed["repo"])
    query = QUERIES[ledger["round"] % len(QUERIES)]
    parameters = urlencode({"q": query + " stars:>=5 fork:false archived:false",
                            "sort": "updated", "order": "desc", "per_page": 12})
    result = json.loads(fetch("https://api.github.com/search/repositories?" + parameters, cache, max_age=86400))
    admitted = [{"repo": names.get(row["full_name"].lower(), row["full_name"]), "id": row["id"], "reason": query}
                for row in result["items"] if eligible(row)
                and row["full_name"].lower() != "miniforge-ai/miniforge"]
    write_json(output / "intake.json", {"query": query, "checked_at": time.time(),
               "screened": len(result["items"]), "eligible": admitted,
               "policy": "MIT/Apache-2.0, public, active, non-fork; metadata only"})
    known = {row["repo"]: row for row in seeds + admitted}
    for repo in visits:
        known.setdefault(repo, {"repo": repo, "reason": "previously admitted source"})
    if not visits:
        chosen = seeds
    else:
        new = [row for row in admitted if row["repo"] not in visits][:2]
        watched = sorted((row for row in known.values() if row["repo"] in visits),
                         key=lambda row: visits[row["repo"]])
        chosen = new + watched[:8 - len(new)]
    path = output / "selection.json"
    write_json(path, chosen)
    # Commit the visit timestamps only after the whole batch succeeds.
    write_json(output / "next-intake.json", {"round": ledger["round"] + 1,
               "visits": dict(visits, **{row["repo"]: time.time() for row in chosen})})
    return path
