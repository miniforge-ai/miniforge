# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock
from unittest.mock import patch

import catalog as app
from assessment import resolve
from catalog import decide
from catalog import merge_catalog
from portal import render


def sample() -> dict:
    return {"id": "idea", "repo": "owner/repo", "commit": "a" * 40, "title": "Useful idea",
            "mechanism": "An explicit invariant", "benefit": "Avoid lost work", "conditions": [],
            "baggage": [], "uncertainties": [], "evidence": [], "license": "MIT"}


class CatalogTest(unittest.TestCase):
    def test_successful_empty_batch_publishes_an_explicit_empty_state_and_advances_intake(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            def extract(cache, batch, *args):
                fixtures = {"catalog.json": {"cards": []}, "sources.json": {"sources": []},
                            "rejections.json": {"rejections": []}, "next-intake.json": {"round": 1, "visits": {}},
                            "intake.json": {"query": "example"}}
                for name, value in fixtures.items():
                    (batch / name).write_text(json.dumps(value))
            with patch.object(app, "shortlist", return_value=state / "selection.json"), \
                 patch.object(app, "run", side_effect=extract), patch.object(app, "Model") as model, \
                 patch.object(app, "assess") as assess, patch.dict(app.os.environ, {"OSS_DISCOVERY_RUN": "empty-batch"}):
                model.return_value.calls = model.return_value.input_bytes = 0
                app.refresh(state, "fixture/model", "refresh", "", "", "")
                assess.assert_not_called()
            self.assertEqual(1, json.loads((state / "cache/intake.json").read_text())["round"])
            self.assertIn("No supported ideas yet", (state / "site/index.html").read_text())
            self.assertEqual([], json.loads((state / "site/catalog.json").read_text())["cards"])

    def test_changed_model_identity_is_reconciled_and_invalid_targets_rejected(self):
        prior = merge_catalog({}, {"cards": [sample()]}, "first")
        key = prior["cards"][0]["key"]
        incoming = {"cards": [dict(sample(), id="renamed")]}
        client = Mock()
        client.ask.return_value = {"matches": [{"id": "renamed", "existing_key": key, "reason": "Same invariant"}]}
        self.assertEqual({"renamed": key}, app.reconcile(prior, incoming, client))
        self.assertEqual({}, app.reconcile(prior, {"cards": [sample()]}, client))
        self.assertEqual(1, client.ask.call_count)
        client.ask.return_value = {"matches": [{"id": "renamed", "existing_key": "invented", "reason": "unsupported"}]}
        with self.assertRaisesRegex(ValueError, "invalid source identity"):
            app.reconcile(prior, incoming, client)

    def test_render_failure_does_not_advance_intake(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            (state / "cache").mkdir()
            (state / "cache/intake.json").write_text('{"round": 7, "visits": {}}')
            def extract(cache, batch, *args):
                fixtures = {"catalog.json": {"cards": [sample()]}, "sources.json": {"sources": []},
                            "rejections.json": {"rejections": []}, "next-intake.json": {"round": 8, "visits": {}},
                            "intake.json": {"query": "example"}}
                for name, value in fixtures.items():
                    (batch / name).write_text(json.dumps(value))
            with patch.object(app, "shortlist", return_value=state / "selection.json"), \
                 patch.object(app, "run", side_effect=extract), patch.object(app, "Model") as model, \
                 patch.object(app, "assess", return_value={"commit": "a" * 40, "assessments": []}), \
                 patch.object(app, "render", side_effect=OSError("render failed")), \
                 patch.dict(app.os.environ, {"OSS_DISCOVERY_RUN": "failed-publication"}):
                model.return_value.calls = model.return_value.input_bytes = 0
                with self.assertRaisesRegex(OSError, "render failed"):
                    app.refresh(state, "fixture/model", "refresh", "", "", "")
            self.assertEqual(7, json.loads((state / "cache/intake.json").read_text())["round"])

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
               "mode": "adapt_idea", "experiment": "Interrupt and resume", "uncertainties": "Static evidence.",
               "evidence": [{"path": "source.clj", "anchor": "unique long integration point"}]}
        files = {"source.clj": "(def unique long integration point)"}
        self.assertIn("#L1", resolve([copy.deepcopy(row)], [sample()], files, "a" * 40)[0]["evidence"][0]["url"])
        self.assertEqual("defer", resolve([copy.deepcopy(row)], [sample()], {"source.clj": "missing"}, "abc")[0]["disposition"])
        self.assertEqual("defer", resolve([dict(row, evidence=[])], [sample()], files, "abc")[0]["disposition"])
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
