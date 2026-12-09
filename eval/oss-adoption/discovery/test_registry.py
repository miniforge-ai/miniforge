# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import unittest

from registry import decide
from registry import merge_assessments
from registry import merge_catalog
from registry import unmatched


def card(identifier: str = "first", repo: str = "owner/repo") -> dict:
    return {"id": identifier, "repo": repo, "commit": "a" * 40, "title": "Checkpoint before transition"}


class RegistryTest(unittest.TestCase):
    def test_refresh_preserves_other_sources_and_first_observation(self):
        initial = merge_catalog({}, {"cards": [card(), card("other", "another/repo")]}, "first")
        revised = dict(card(), commit="b" * 40)
        result = merge_catalog(initial, {"cards": [revised]}, "second")
        self.assertEqual(2, len(result["cards"]))
        self.assertEqual("first", result["cards"][0]["first_seen"])
        self.assertEqual("b" * 40, result["cards"][0]["commit"])
        self.assertNotIn("assessments", result)

    def test_decision_boundary_preserves_other_choices_and_rejects_invalid_input(self):
        cards = merge_catalog({}, {"cards": [card(), card("other")]}, "first")["cards"]
        key, other = [row["key"] for row in cards]
        choices = decide(cards, {}, other, "table", "Wait for partitions", "now")
        adopted = decide(cards, choices, key, "adopt", "Ready for an experiment", "now")
        self.assertEqual(2, len(adopted))
        self.assertEqual(choices, decide(cards, adopted, key, "reopen", "Reconsider", "later"))
        with self.assertRaises(ValueError):
            decide(cards, choices, "invented", "adopt", "reason", "now")
        with self.assertRaises(ValueError):
            decide(cards, choices, key, "table", "", "now")

    def test_identity_alias_survives_source_revision_and_model_id_changes(self):
        first = merge_catalog({}, {"cards": [card()]}, "first")
        key = first["cards"][0]["key"]
        revised = dict(card("renamed", repo="OWNER/REPO"), commit="b" * 40, title="Durable transition checkpoints")
        self.assertEqual([revised], unmatched(first, {"cards": [revised]}))
        second = merge_catalog(first, {"cards": [revised]}, "second", {"renamed": key})
        self.assertEqual(1, len(second["cards"]))
        self.assertEqual(key, second["cards"][0]["key"])
        self.assertEqual("first", second["cards"][0]["first_seen"])
        third = merge_catalog(second, {"cards": [revised]}, "third")
        self.assertEqual([], unmatched(third, {"cards": [revised]}))
        self.assertEqual(key, third["cards"][0]["key"])
        same = merge_catalog(first, {"cards": [card(repo="OWNER/REPO")]}, "same")
        self.assertEqual(key, same["cards"][0]["key"])
        self.assertEqual(1, len(same["cards"]))

    def test_late_source_assessment_keeps_its_snapshot_and_leaves_active_review(self):
        cards = merge_catalog({}, {"cards": [dict(card(), commit="b" * 40)]}, "now")["cards"]
        key = cards[0]["id"]
        incoming = {"commit": "c" * 40, "assessments": [{"id": key, "disposition": "review", "priority": 1, "source_commit": "a" * 40}]}
        packet = merge_assessments({}, incoming, cards, "now")
        self.assertEqual("a" * 40, packet["assessments"][0]["source_commit"])
        self.assertTrue(packet["assessments"][0]["stale"])
        self.assertEqual([], packet["review_ids"])

    def test_identity_matches_cannot_cross_repositories_or_collapse_two_cards(self):
        prior = merge_catalog({}, {"cards": [card()]}, "first")
        key = prior["cards"][0]["key"]
        with self.assertRaisesRegex(ValueError, "same source"):
            merge_catalog(prior, {"cards": [card("other", "another/repo")]}, "second", {"other": key})
        with self.assertRaisesRegex(ValueError, "Two incoming"):
            merge_catalog(prior, {"cards": [card("one"), card("two")]}, "second", {"one": key, "two": key})
        two = merge_catalog(prior, {"cards": [card("another")]}, "second")
        other_key = two["cards"][1]["key"]
        with self.assertRaisesRegex(ValueError, "alias ownership"):
            merge_catalog(two, {"cards": [card()]}, "third", {"first": other_key})

    def test_decisions_remain_attached_to_a_reconciled_identity(self):
        prior = merge_catalog({}, {"cards": [card()]}, "first")
        key = prior["cards"][0]["key"]
        choices = decide(prior["cards"], {}, key, "table", "Wait for partitioning", "now")
        revised = merge_catalog(prior, {"cards": [card("renamed")]}, "later", {"renamed": key})
        self.assertEqual("table", choices[revised["cards"][0]["key"]]["decision"])
        self.assertEqual({}, decide(revised["cards"], choices, key, "reopen", "Ready", "later"))

    def test_prior_product_fit_retains_provenance_outside_the_active_queue(self):
        cards = merge_catalog({}, {"cards": [card(), card("second")]}, "first")["cards"]
        first_id, second_id = [row["id"] for row in cards]
        old = {"commit": "b" * 40, "scope": "Earlier bounded inspection", "inspected_files": ["earlier.clj"],
               "assessments": [{"id": first_id, "disposition": "review", "priority": 1, "source_commit": "a" * 40,
                "experiment": "Interrupt a transition", "evidence": [{"url": "https://example.test/old-snapshot"}]}]}
        incoming = {"commit": "c" * 40, "scope": "Current bounded inspection", "inspected_files": ["current.clj"],
                    "assessments": [{"id": second_id, "disposition": "review", "priority": 1, "source_commit": "a" * 40}]}
        cards[0] = dict(cards[0], commit="d" * 40)
        packet = merge_assessments(old, incoming, cards, "now")
        retained = packet["assessments"][0]
        self.assertEqual("b" * 40, retained["target_commit"])
        self.assertEqual("a" * 40, retained["source_commit"])
        self.assertEqual("Interrupt a transition", retained["experiment"])
        self.assertTrue(retained["stale"])
        self.assertEqual(["earlier.clj"], retained["inspected_files"])
        self.assertEqual("Earlier bounded inspection", retained["scope"])
        self.assertEqual("defer", retained["disposition"])
        self.assertEqual([second_id], packet["review_ids"])
        self.assertFalse(packet["assessments"][1]["stale"])
