# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Resolve generated review-card anchors against the pinned public source files."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
from urllib.parse import quote

from collect import require_sha


def unique_anchor(content: str, anchor: str) -> bool:
    first = content.find(anchor)
    return len(anchor) >= 20 and first >= 0 and content.find(anchor, first + 1) < 0


def verify(cache: Path, proposals: Path, output: Path) -> None:
    inputs = json.loads((cache / "public-evidence.json").read_text())
    sources = {entry["repo"]: entry for entry in inputs}
    cards = json.loads(proposals.read_text())["cards"]
    ids = set()
    counts = {}
    resolved = []
    for card in cards:
        required = {"id", "repo", "commit", "title", "mechanism", "benefit",
                    "conditions", "baggage", "uncertainties", "evidence"}
        if set(card) != required or card["id"] in ids:
            raise ValueError(f"Malformed or duplicate card: {card.get('id')}")
        ids.add(card["id"])
        require_sha(card["commit"])
        entry = sources[card["repo"]]
        if card["commit"] != entry["commit"]:
            raise ValueError(f"Wrong source revision: {card['id']}")
        counts[card["repo"]] = counts.get(card["repo"], 0) + 1
        if counts[card["repo"]] > 2 or not card["evidence"]:
            raise ValueError(f"Card budget exceeded or evidence missing: {card['id']}")
        files = {file["path"]: file for file in entry.get("source_files", [])}
        evidence = []
        for citation in card["evidence"]:
            if set(citation) != {"path", "anchor", "claim", "kind"} or citation["kind"] not in ("implementation", "docs"):
                raise ValueError(f"Unexpected evidence fields or kind: {card['id']}")
            source = files[citation["path"]]
            content = Path(source["local_path"]).read_bytes().decode("utf-8")
            if hashlib.sha256(content.encode()).hexdigest() != source["sha256"]:
                raise ValueError("Materialized source differs from its captured digest")
            anchor = citation["anchor"]
            if not unique_anchor(content, anchor):
                raise ValueError(f"Anchor needs one unambiguous match: {card['id']} {citation['path']} {anchor!r}")
            start = content[:content.index(anchor)].count("\n") + 1
            end = start + anchor.count("\n")
            path = quote(citation["path"], safe="/")
            url = f"https://github.com/{card['repo']}/blob/{card['commit']}/{path}#L{start}-L{end}"
            evidence.append(dict(citation, start_line=start, end_line=end,
                                 source_sha256=source["sha256"], url=url))
        resolved.append(dict(card, evidence=evidence, license=entry["license"]))
    output.write_text(json.dumps({"cards": resolved}, indent=2) + "\n")
    print(f"Resolved {len(resolved)} cards and {sum(len(card['evidence']) for card in resolved)} source anchors.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("cache", type=Path)
    parser.add_argument("proposals", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    verify(args.cache, args.proposals, args.output)
