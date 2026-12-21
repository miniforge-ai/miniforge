# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Static catalog projection. All upstream text is escaped before HTML rendering."""
from __future__ import annotations

import html
import json
from pathlib import Path

import re

ESC = html.escape
CONTENT_HEADER = '<!--\n  Title: Miniforge.ai\n  Author: Christopher Lester (christopher@miniforge.ai)\n  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.\n-->\n'


PUBLIC_FIELDS = frozenset("id card_key title source_repo source_commit assessment_commit target_repo baseline_commit branch run_url status started_at updated_at head_commit pr_number pr_url merge_commit adoption_head adoption_checked_at reason factory_review_passed experiment_passed experiment".split())


def project_implementations(ledger: dict) -> dict:
    if ledger.get("schema_version") != 1 or not isinstance(ledger.get("attempts"), list):
        raise ValueError("Implementation history requires schema_version 1 and an attempts list")
    return {"schema_version": 1, "attempts": [{key: value for key, value in row.items() if key in PUBLIC_FIELDS}
                                             for row in ledger["attempts"]]}


def latest_implementations(ledger: dict) -> dict:
    return {row["card_key"]: row for row in ledger["attempts"]}


def implementation_history(ledger: dict, key: str) -> str:
    rows = [row for row in ledger["attempts"] if row["card_key"] == key]
    if not rows:
        return ""
    items = []
    for row in reversed(rows):
        status = html.escape(row["status"])
        reason = html.escape(row.get("reason", "").replace("_", " "))
        links = []
        for label, value in (("Implementation PR", row.get("pr_url", "")), ("Workflow receipt", row.get("run_url", ""))):
            if re.fullmatch(r"https://github\.com/miniforge-ai/miniforge/(pull|actions/runs)/[0-9]+", value):
                links.append(f'<a href="{html.escape(value, quote=True)}">{label}</a>')
        proof = "Frozen regression comparison passed." if row.get("experiment_passed") else "Benefit has not been demonstrated."
        items.append(f'<li><b>{status}</b>: {reason} {proof} {" · ".join(links)}</li>')
    return '<details open><summary>Implementation outcomes</summary><ul>' + "".join(items) + '</ul></details>'


def paragraphs(values: list[str]) -> str:
    return "<ul>" + "".join("<li>" + ESC(value) + "</li>" for value in values) + "</ul>"


def _needs_review(card: dict, attempts: dict) -> bool:
    attempt = attempts.get(card["key"])
    return not attempt or (attempt["status"] not in {"running", "pr_open", "adopted"}
                           and attempt.get("source_commit") != card["commit"])


def render(output: Path, catalog: dict, packet: dict, receipt: dict, decisions: dict, implementations: dict | None = None) -> None:
    product = output / "products" / "miniforge"
    product.mkdir(parents=True, exist_ok=True)
    (product / "decisions.json").write_text(json.dumps(decisions, indent=2) + "\n")
    implementations = project_implementations(implementations or {"schema_version": 1, "attempts": []})
    (product / "implementations.json").write_text(json.dumps(implementations, indent=2) + "\n")
    attempts = latest_implementations(implementations)
    rows = {row["id"]: row for row in packet["assessments"]}
    cards = catalog["cards"]
    active = set(packet.get("review_ids", [row["id"] for row in packet["assessments"] if row["disposition"] == "review"]))
    selected = sorted((card for card in cards if card["id"] in active and card["key"] not in decisions
                       and _needs_review(card, attempts)),
                      key=lambda card: rows[card["id"]]["priority"])
    sections = []
    updated = f"Updated {receipt['completed_at']}" if receipt.get("completed_at") else "No completed discovery run yet"
    summary = [CONTENT_HEADER, "# Miniforge improvement catalog", "", updated, "",
               f"{len(cards)} mechanism cards; {len(selected)} suggestions for direct review.", ""]
    for card in sorted(cards, key=lambda card: (card not in selected,
                       rows.get(card["id"], {}).get("priority", 99), card["title"])):
        row = rows.get(card["id"])
        key = card["key"]
        decision = decisions.get(key)
        attempt = attempts.get(key)
        status = (attempt["status"] if attempt and not _needs_review(card, attempts)
                  else decision["decision"] if decision else row["disposition"] if row else "catalog")
        implementation = implementation_history(implementations, key)
        links = " · ".join(f'<a href="{ESC(e["url"], quote=True)}">Source {i+1}</a>'
                           for i, e in enumerate(card["evidence"]))
        fit = ""
        if row:
            local = " · ".join(f'<a href="{ESC(e["url"], quote=True)}">Product evidence {i+1}</a>'
                               for i, e in enumerate(row["evidence"]))
            fit = (f'<h3>Fit for Miniforge</h3><p><b>{ESC(row["category"])} · {ESC(row["mode"])} '
                   f'· {ESC(row["effort"])} effort</b></p><p>{ESC(row["benefit"])}</p>'
                   f'<p>{ESC(row["rationale"])}</p><h3>Smallest useful experiment</h3>'
                   f'<p>{ESC(row["experiment"]) if row["experiment"].strip() else "No experiment proposed until product fit is established."}</p>'
                   f'<p>{ESC(row["uncertainties"])}</p>{local}')
            if row.get("target_commit"):
                basis = f'Source {ESC(row["source_commit"][:12])} · ' if row.get("source_commit") else ""
                fit += f'<p class="meta">{basis}Miniforge {ESC(row["target_commit"][:12])}. '
                fit += 'Earlier assessment; awaiting reevaluation.</p>' if row.get("stale") else 'Current review batch.</p>'
        recorded = (f'<p class="decision"><b>Your decision: {ESC(decision["decision"])}</b> '
                    f'{ESC(decision["reason"])}</p>') if decision else ""
        # Feedback is an authenticated workflow dispatch, never a public mutation endpoint.
        action = "https://github.com/miniforge-ai/miniforge/actions/workflows/oss-discovery.yml"
        searchable = " ".join((card["title"], card["repo"], card["mechanism"], status))
        sections.append(f'<article data-status="{ESC(status)}" data-search="{ESC(searchable, quote=True)}">'
                        f'<span class="badge">{ESC(status)}</span><h2>{ESC(card["title"])}</h2>'
                        f'<p class="meta">{ESC(card["repo"])} · {ESC(card["license"])} · '
                        f'{ESC(card["commit"][:12])}</p>{implementation}{recorded}<p>{ESC(card["mechanism"])}</p>'
                        f'<details><summary>Conditions, baggage, and evidence</summary>'
                        f'{paragraphs(card["conditions"] + card["baggage"] + card["uncertainties"])}'
                        f'{links}</details>{fit}<details><summary>Record an adoption or table decision</summary>'
                        f'<p>Copy this card key, open <a href="{action}">Run workflow</a>, select decide, '
                        f'and enter the key, decision, and a public reason or revisit condition.</p>'
                        f'<code>{ESC(key)}</code></details></article>')
        if row and row["disposition"] == "review" and not decision and _needs_review(card, attempts):
            summary.extend([f"## {row['priority']}. {card['title']}", "", row["benefit"], "", row["experiment"], ""])
    checks = "Citation anchors verified. Implementation outcomes distinguish merged changes, completed comparisons, and tabled attempts."
    page = ('<!doctype html><html lang="en"><meta charset="utf-8">'
            '<meta name="viewport" content="width=device-width, initial-scale=1">'
            '<title>Miniforge improvement catalog</title>'
            '<style>body{background:#f5f5f0;color:#182625;font:16px/1.6 system-ui;margin:0}'
            'main{max-width:1050px;margin:auto;padding:40px 22px}h1{font-size:2.4rem;line-height:1.2}'
            'h2{font-size:1.35rem}h3{font-size:1rem;margin-bottom:0}a{color:#155e63}'
            '.toolbar{position:sticky;top:0;background:#f5f5f0;padding:16px 0;display:flex;gap:12px;flex-wrap:wrap}'
            'input,select{font:inherit;padding:10px;border:1px solid #8b9995;border-radius:6px}'
            'input{flex:1;min-width:200px}article{background:white;padding:25px;margin:18px 0;border:1px solid #d9dfd9;'
            'border-radius:10px}.badge{background:#dceee5;padding:3px 10px;border-radius:20px;font-size:.85rem}'
            '.meta,footer{color:#52625c;font-size:.9rem}summary{cursor:pointer}details{margin:14px 0}'
            'code{overflow-wrap:anywhere}.decision{background:#fff1cf;padding:12px}[hidden]{display:none!important}</style>'
            '<main><p>MINIFORGE · OSS DISCOVERY</p><h1>Ideas worth bringing home.</h1>'
            '<p>Reusable mechanisms, their baggage, and evidence of where they could improve Miniforge.</p>'
            + ('<p>No supported ideas yet. Future refreshes will keep looking.</p>' if not cards else '') +
            f'<p>{len(cards)} catalog cards · up to {len(selected)} direct-review candidates · '
            f'{ESC(updated)}</p>'
            '<p><a href="catalog.json">Generic OSS catalog JSON</a> · '
            '<a href="products/miniforge/assessment.json">Miniforge assessment JSON</a> · '
            '<a href="products/miniforge/decisions.json">Review decisions JSON</a> · '
            '<a href="products/miniforge/evaluation.json">Evaluation JSON</a> · '
            '<a href="products/miniforge/implementations.json">Implementation outcomes JSON</a> · '
            '<a href="receipt.json">Run receipt</a> · <a href="sources.json">Source licenses</a> · '
            '<a href="rejections.json">Rejected extractions</a></p>'
            '<p>Product comparison uses public GitHub code only. Private repository inputs are not admitted.</p>'
            '<div class="toolbar"><input id="search" type="search" aria-label="Search catalog" '
            'placeholder="Search mechanisms, repositories, or ideas">'
            '<select id="scope" aria-label="Filter catalog"><option value="review">Needs your review</option>'
            '<option value="all">All catalog cards</option><option value="defer">Deferred</option>'
            '<option value="suppress">Suppressed</option><option value="adopt">Marked for adoption</option>'
            '<option value="table">Your table decisions</option><option value="running">Implementing</option>'
            '<option value="pr_open">Awaiting validation</option><option value="adopted">Adopted</option>'
            '<option value="tabled">Implementation tabled</option><option value="failed">Failed attempts</option></select><span id="count" role="status"></span></div>'
            '<p id="empty" hidden>No cards match this view. Try All catalog cards or another search.</p>'
            + "".join(sections) + f'<footer>{ESC(checks)} '
            f'<a href="{ESC(receipt.get("run_url", "receipt.json"), quote=True)}">Refresh receipt</a> · '
            '<a href="https://github.com/miniforge-ai/miniforge/actions/workflows/oss-discovery.yml">Discovery health</a> · '
            '<a href="https://github.com/miniforge-ai/miniforge/actions/workflows/oss-improvement.yml">Improvement health</a></footer></main>'
            '<script>const search=document.querySelector("#search"),scope=document.querySelector("#scope");'
            'function filter(){let n=0;document.querySelectorAll("article").forEach(a=>{'
            'a.hidden=!(scope.value==="all"||a.dataset.status===scope.value)||'
            '!a.dataset.search.toLowerCase().includes(search.value.toLowerCase());if(!a.hidden)n++});'
            'document.querySelector("#count").textContent=n+" shown";document.querySelector("#empty").hidden=n>0}'
            'search.addEventListener("input",filter);scope.addEventListener("change",filter);filter();</script></html>')
    (output / "index.html").write_text(CONTENT_HEADER + page)
    (output / "SUMMARY.md").write_text("\n".join(summary) + "\n")
    (output / ".nojekyll").touch()
