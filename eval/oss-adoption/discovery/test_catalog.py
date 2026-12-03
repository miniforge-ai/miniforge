# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock
from unittest.mock import patch

import catalog as app
from assessment import resolve
from registry import merge_catalog
from portal import render


def sample() -> dict:
    return {"id": "idea", "repo": "owner/repo", "commit": "a" * 40, "title": "Useful idea",
            "mechanism": "An explicit invariant", "benefit": "Avoid lost work", "conditions": [],
            "baggage": [], "uncertainties": [], "license": "MIT",
            "evidence": [{"path": "source.py", "kind": "implementation", "claim": "An explicit invariant",
                          "anchor": "persist_checkpoint_before_transition()", "start_line": 1, "end_line": 1,
                          "source_sha256": hashlib.sha256(b"persist_checkpoint_before_transition()").hexdigest(),
                          "url": "https://github.com/owner/repo/blob/" + "a" * 40 + "/source.py#L1"}]}


class CatalogTest(unittest.TestCase):
    def test_invalid_registry_state_is_rejected_before_crawling_or_model_calls(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            (state / "site").mkdir()
            for value in ({"cards": [sample()]}, {"schema_version": 1, "cards": [{"source_id": "raw"}]}):
                (state / "site/catalog.json").write_text(json.dumps(value))
                with patch.object(app, "Model") as model, patch.object(app, "shortlist") as intake:
                    with self.assertRaisesRegex(ValueError, "registry schema_version"):
                        app.refresh(state, "fixture/model", "refresh", "", "", "")
                    model.assert_not_called()
                    intake.assert_not_called()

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

    def test_review_requires_real_product_evidence_and_unique_ranks(self):
        row = {"id": "idea", "disposition": "review", "priority": 1,
               "category": "problem_fix", "benefit": "Resume safely", "rationale": "Concrete integration", "effort": "small",
               "mode": "adapt_idea", "experiment": "Interrupt and resume", "uncertainties": "Static evidence.",
               "evidence": [{"path": "source.clj", "anchor": "unique long integration point"}]}
        files = {"source.clj": "(def unique long integration point)"}
        self.assertIn("#L1", resolve([copy.deepcopy(row)], [sample()], files, "a" * 40)[0]["evidence"][0]["url"])
        self.assertEqual("defer", resolve([copy.deepcopy(row)], [sample()], {"source.clj": "missing"}, "abc")[0]["disposition"])
        self.assertEqual("defer", resolve([dict(row, evidence=[])], [sample()], files, "abc")[0]["disposition"])
        with self.assertRaises(ValueError):
            resolve([row, dict(row, id="other")], [sample(), dict(sample(), id="other")], files, "abc")

    def test_portal_escapes_untrusted_text_and_preserves_feedback(self):
        card = merge_catalog({}, {"cards": [dict(sample(), title="<script>alert(1)</script>",
                                               mechanism="<img src=x onerror=alert(1)>")]}, "now")["cards"][0]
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
            self.assertNotIn("<img src=x", content)
            self.assertEqual("table", json.loads((output / "products/miniforge/decisions.json").read_text())[card["key"]]["decision"])
