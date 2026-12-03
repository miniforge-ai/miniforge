# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import copy
import json
from pathlib import Path
import tempfile
import unittest

from assessment import resolve
from catalog import decide
from catalog import merge_catalog
from portal import render


def sample() -> dict:
    return {"id": "idea", "repo": "owner/repo", "commit": "a" * 40, "title": "Useful idea",
            "mechanism": "An explicit invariant", "benefit": "Avoid lost work", "conditions": [],
            "baggage": [], "uncertainties": [], "evidence": [], "license": "MIT"}


class CatalogTest(unittest.TestCase):
    def test_refresh_keeps_other_sources_and_first_observation(self):
        first = merge_catalog({}, {"cards": [sample()]}, "first")
        updated = dict(sample(), commit="b" * 40)
        second = merge_catalog(first, {"cards": [updated, dict(sample(), id="another")]}, "second")
        self.assertEqual(2, len(second["cards"]))
        self.assertEqual("first", second["cards"][0]["first_seen"])
        self.assertEqual("b" * 40, second["cards"][0]["commit"])
        self.assertNotIn("assessments", second)

    def test_decisions_require_known_card_and_keep_other_decisions(self):
        cards = merge_catalog({}, {"cards": [sample()]}, "first")["cards"]
        key = cards[0]["key"]
        decision = decide(cards, {}, key, "table", "Revisit when ETL has partitions", "now")
        self.assertEqual("table", decision[key]["decision"])
        self.assertEqual({}, decide(cards, decision, key, "reopen", "Need changed", "later"))
        with self.assertRaises(ValueError):
            decide(cards, {}, "invented", "adopt", "reason", "now")
        with self.assertRaises(ValueError):
            decide(cards, {}, key, "table", "", "now")

    def test_review_requires_real_product_evidence_and_unique_ranks(self):
        row = {"id": "idea", "disposition": "review", "priority": 1,
               "evidence": [{"path": "source.clj", "anchor": "unique long integration point"}]}
        files = {"source.clj": "(def unique long integration point)"}
        self.assertIn("#L1", resolve([copy.deepcopy(row)], [sample()], files, "a" * 40)[0]["evidence"][0]["url"])
        with self.assertRaisesRegex(ValueError, "unique source anchor"):
            resolve([copy.deepcopy(row)], [sample()], {"source.clj": "missing"}, "abc")
        with self.assertRaisesRegex(ValueError, "implementation evidence"):
            resolve([dict(row, evidence=[])], [sample()], files, "abc")
        with self.assertRaises(ValueError):
            resolve([row, dict(row, id="other")], [sample(), dict(sample(), id="other")], files, "abc")

    def test_portal_escapes_untrusted_text_and_preserves_feedback(self):
        card = merge_catalog({}, {"cards": [dict(sample(), title="<script>alert(1)</script>")]}, "now")["cards"][0]
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            render(output, {"cards": [card]}, {"assessments": []},
                   {"completed_at": "now", "run_url": "https://github.com/miniforge-ai/miniforge/actions"},
                   {card["key"]: {"decision": "table", "reason": "<unsafe>"}})
            content = (output / "index.html").read_text()
            self.assertIn("&lt;script&gt;", content)
            self.assertIn("&lt;unsafe&gt;", content)
            self.assertIn('data-status="table"', content)
            self.assertNotIn("<script>alert", content)
            self.assertEqual("table", json.loads((output / "products/miniforge/decisions.json").read_text())[card["key"]]["decision"])
