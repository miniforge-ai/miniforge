# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock
from unittest.mock import patch

import catalog as app
from registry import merge_catalog
from portal import render
from portal import implementation_history
from portal import _needs_review


def sample() -> dict:
    return {"id": "idea", "repo": "owner/repo", "commit": "a" * 40, "title": "Useful idea",
            "mechanism": "An explicit invariant", "benefit": "Avoid lost work", "conditions": [],
            "baggage": [], "uncertainties": [], "license": "MIT",
            "evidence": [{"path": "source.py", "kind": "implementation", "claim": "An explicit invariant",
                          "anchor": "persist_checkpoint_before_transition()", "start_line": 1, "end_line": 1,
                          "source_sha256": hashlib.sha256(b"persist_checkpoint_before_transition()").hexdigest(),
                          "url": "https://github.com/owner/repo/blob/" + "a" * 40 + "/source.py#L1"}]}


class CatalogTest(unittest.TestCase):
    def test_focus_reserves_one_inspection_slot_and_respects_prior_decisions(self) -> None:
        cards = [{"key": str(n), "last_seen": f"2026-12-{n:02d}"} for n in range(1, 19)]
        recent = app.assessment_cards(cards, {}, "")
        self.assertEqual(cards[:1:-1], recent)
        self.assertEqual(recent, app.assessment_cards(cards, {}, "11"))
        self.assertEqual(recent[:-1] + [cards[0]], app.assessment_cards(cards, {}, "1"))
        for blocked in ("missing", "1"):
            with self.assertRaises(ValueError):
                app.assessment_cards(cards, {"1": {"decision": "table"}}, blocked)

    def test_projection_before_first_discovery_publishes_an_honest_empty_catalog(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            with patch.object(app, "Model") as model, patch.object(app, "shortlist") as intake:
                app.refresh(state, "fixture/model", "project", "", "", "")
                model.assert_not_called()
                intake.assert_not_called()
            self.assertEqual({}, app.read(state / "site/receipt.json", None))
            self.assertEqual([], app.read(state / "site/catalog.json", {})["cards"])
            for name in ("index.html", "SUMMARY.md"):
                self.assertIn("No completed discovery run yet", (state / "site" / name).read_text())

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
        incoming = {"cards": [dict(sample(), id="renamed", repo="Owner/Repo")]}
        client = Mock()
        client.ask.return_value = {"matches": [{"id": "renamed", "existing_key": key, "reason": "Same invariant"}]}
        self.assertEqual({"renamed": key}, app.reconcile(prior, incoming, client))
        self.assertEqual({}, app.reconcile(prior, {"cards": [sample()]}, client))
        self.assertEqual(1, client.ask.call_count)
        client.ask.return_value = {"matches": [{"id": "renamed", "existing_key": "invented", "reason": "unsupported"}]}
        with self.assertRaisesRegex(ValueError, "invalid source identity"):
            app.reconcile(prior, incoming, client)

    def test_failed_refresh_and_decision_preserve_the_entire_published_result(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            (state / "cache").mkdir()
            app.write_json(state / "cache/intake.json", {"round": 7, "visits": {}})
            site = state / "site"
            (site / "products/miniforge").mkdir(parents=True)
            prior = merge_catalog({}, {"cards": [sample()]}, "first")
            key = prior["cards"][0]["key"]
            packet = {"commit": "a" * 40, "assessments": []}
            receipt = {"completed_at": "before", "run_url": "https://github.com/miniforge-ai/miniforge/actions"}
            app.write_json(site / "catalog.json", prior)
            app.write_json(site / "receipt.json", receipt)
            app.write_json(site / "products/miniforge/assessment.json", packet)
            render(site, prior, packet, receipt, {})
            before = {p.relative_to(site): p.read_bytes() for p in site.rglob("*") if p.is_file()}
            def extract(cache, batch, *args):
                fixtures = {"catalog.json": {"cards": [dict(sample(), commit="b" * 40)]},
                            "sources.json": {"sources": []}, "rejections.json": {"rejections": []},
                            "next-intake.json": {"round": 8, "visits": {}}, "intake.json": {"query": "example"}}
                for name, value in fixtures.items():
                    app.write_json(batch / name, value)
            def assess(cache, output, cards, client, implementations=None, **kwargs):
                self.assertEqual(key, kwargs["focus"])
                return {"commit": "b" * 40, "assessments": [{"id": cards[0]["id"], "source_commit": "b" * 40,
                        "disposition": "defer", "priority": 0}]}
            def fail_render(output, *args):
                (output / "index.html").write_text("partial render")
                raise OSError("render failed")
            with patch.object(app, "shortlist"), patch.object(app, "run", side_effect=extract), \
                 patch.object(app, "Model") as model, patch.object(app, "assess", side_effect=assess), \
                 patch.object(app, "render", side_effect=fail_render), \
                 patch.dict(app.os.environ, {"OSS_DISCOVERY_RUN": "failed-publication"}):
                model.return_value.calls = model.return_value.input_bytes = 0
                for action in ("refresh", "decide"):
                    with self.assertRaisesRegex(OSError, "render failed"):
                        app.refresh(state, "fixture/model", action, key, "table", "test")
                    self.assertEqual(before, {p.relative_to(site): p.read_bytes() for p in site.rglob("*") if p.is_file()})
            self.assertEqual(7, app.read(state / "cache/intake.json", {})["round"])
            self.assertFalse((state / "history").exists())
            with patch.object(app, "Model") as model:
                app.refresh(state, "fixture/model", "decide", key, "table", "test")
                self.assertEqual("table", app.read(site / "products/miniforge/decisions.json", {})[key]["decision"])
                app.refresh(state, "fixture/model", "decide", key, "reopen", "test complete")
                self.assertEqual({}, app.read(site / "products/miniforge/decisions.json", {}))
                model.assert_not_called()

    def test_outcome_projection_uses_no_model_and_keeps_generic_facts_unchanged(self):
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory)
            catalog = merge_catalog({}, {"cards": [sample()]}, "first")
            key = catalog["cards"][0]["key"]
            packet = {"commit": "a" * 40, "assessments": []}
            receipt = {"completed_at": "before", "run_url": "https://github.com/miniforge-ai/miniforge/actions"}
            (state / "site/products/miniforge").mkdir(parents=True)
            (state / "products/miniforge").mkdir(parents=True)
            history = {"schema_version": 1, "attempts": [{"id": "attempt", "card_key": key,
                       "status": "adopted", "experiment_passed": True,
                       "pr_url": "https://github.com/miniforge-ai/miniforge/pull/42", "runtime_handle": "private"}]}
            app.write_json(state / "site/catalog.json", catalog)
            app.write_json(state / "site/receipt.json", receipt)
            app.write_json(state / "site/products/miniforge/assessment.json", packet)
            app.write_json(state / "products/miniforge/implementations.json", history)
            with patch.object(app, "Model") as model:
                app.refresh(state, "fixture/model", "project", "", "", "")
                model.assert_not_called()
            self.assertEqual(catalog, app.read(state / "site/catalog.json", {}))
            published = app.read(state / "site/products/miniforge/implementations.json", {})
            report = app.read(state / "site/products/miniforge/evaluation.json", {})
            self.assertEqual(0, report["lifetime"]["adopted_per_attempt"]["count"])
            self.assertIn("evaluation.json", (state / "site/index.html").read_text())
            self.assertNotIn("runtime_handle", published["attempts"][0])
            self.assertIn("Frozen regression comparison passed", (state / "site/index.html").read_text())
            self.assertIn("/pull/42", (state / "site/index.html").read_text())
            self.assertEqual(history, app.read(state / "products/miniforge/implementations.json", {}))

    def test_completed_implementations_leave_the_attention_queue_until_source_changes(self):
        card = dict(sample(), key="idea")
        for status in ("running", "pr_open", "adopted", "tabled", "failed"):
            attempts = {"idea": {"status": status, "source_commit": card["commit"]}}
            self.assertFalse(_needs_review(card, attempts))
        self.assertTrue(_needs_review(card, {}))
        self.assertTrue(_needs_review(card, {"idea": {"status": "tabled", "source_commit": "b" * 40}}))
        self.assertFalse(_needs_review(card, {"idea": {"status": "adopted", "source_commit": "b" * 40}}))

    def test_new_source_revision_returns_to_the_visible_review_filter(self):
        with tempfile.TemporaryDirectory() as directory:
            catalog = merge_catalog({}, {"cards": [sample()]}, "first")
            card = catalog["cards"][0]
            packet = {"assessments": [{"id": card["id"], "priority": 1, "disposition": "review",
                      "category": "gap", "mode": "adapt_idea", "effort": "small", "benefit": "useful",
                      "rationale": "changed source", "experiment": "compare", "uncertainties": "", "evidence": []}]}
            history = {"schema_version": 1, "attempts": [{"card_key": card["key"], "status": "tabled",
                       "source_commit": "b" * 40}]}
            render(Path(directory), catalog, packet, {"completed_at": "now", "run_url": ""}, {}, history)
            html = (Path(directory) / "index.html").read_text()
            self.assertIn('<article data-status="review"', html)
            self.assertIn("up to 1 direct-review candidates", html)

    def test_implementation_text_is_escaped_and_links_are_restricted(self):
        history = {"schema_version": 1, "attempts": [{"card_key": "idea", "status": "tabled",
                   "reason": "<script>attack</script>", "run_url": "javascript:attack()"}]}
        rendered = implementation_history(history, "idea")
        self.assertIn("&lt;script&gt;", rendered)
        self.assertNotIn("javascript:", rendered)

    def test_promotion_rolls_back_and_recovers_an_interrupted_directory_swap(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            published, staged = root / "site", root / "stage"
            for path, text in ((published, "old"), (staged, "new")):
                path.mkdir()
                (path / "index.html").write_text(text)
            rename = Path.rename
            def fail_stage(path, target):
                if path == staged:
                    raise OSError("swap failed")
                return rename(path, target)
            with patch.object(Path, "rename", fail_stage), self.assertRaisesRegex(OSError, "swap failed"):
                app.promote(staged, published)
            self.assertEqual("old", (published / "index.html").read_text())
            published.rename(root / "site.previous")
            app.recover(published)
            self.assertEqual("old", (published / "index.html").read_text())
            app.promote(staged, published)
            self.assertEqual("new", (published / "index.html").read_text())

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
