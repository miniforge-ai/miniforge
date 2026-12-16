# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import unittest

from evaluation.interface import evaluate


class EvaluationTest(unittest.TestCase):
    def test_resolution_uses_all_ranked_cards_but_gap_rate_uses_only_decided_audits(self):
        ranked = ["first", "second", "present", "unsure", "unlabeled"]
        keys = ranked + ["deferred", "stale"]
        cards = [dict(key=key, commit="s") for key in keys]
        assessments = [dict(id=key, target_commit="t", source_commit="s", stale=key == "stale",
                            disposition="defer" if key == "deferred" else "review",
                            category="unknown" if key == "deferred" else "new_capability")
                       for key in keys]
        packet = dict(commit="t", assessments=assessments, review_ids=ranked)
        labels = {"first": "gap", "second": "gap", "present": "existing", "unsure": "uncertain",
                  "deferred": "gap", "stale": "gap"}
        audits = [dict(card_key=key, target_commit="t", source_commit="s", label=label, evidence="source")
                  for key, label in labels.items()]
        result = evaluate({"cards": cards}, packet, {"attempts": []}, audits)
        self.assertEqual((7, 6, 5), (result["cards"], result["fresh"], result["ranked"]))
        self.assertEqual({"new_capability": 5, "unknown": 1}, result["model_categories"])
        self.assertEqual(audits[:4], result["audits"])
        self.assertEqual({"count": 3, "total": 5, "rate": 3 / 5}, result["resolved_per_ranked"])
        self.assertEqual({"count": 2, "total": 3, "rate": 2 / 3}, result["gap_per_resolved"])

    def test_only_identical_revisions_can_resolve_a_recommendation(self):
        catalog = {"cards": [dict(key="a", commit="s")]}
        row = dict(id="a", target_commit="t", source_commit="s", disposition="review", stale=False)
        packet = dict(commit="t", assessments=[row], review_ids=["a"])
        audit = dict(card_key="a", source_commit="s", target_commit="t", label="existing", evidence="symbol")
        for change in [dict(label="uncertain"), dict(source_commit="old"), dict(target_commit="old"), {}]:
            result = evaluate(catalog, packet, {"attempts": []}, [dict(audit, **change)])
            self.assertEqual(None if change else 0, result["gap_per_resolved"]["rate"])
            self.assertIsNone(result["lifetime"]["adopted_per_attempt"]["rate"])
        with self.assertRaises(ValueError):
            evaluate(catalog, packet, {"attempts": []}, [audit, audit])
        row["stale"] = True
        self.assertEqual(0, evaluate(catalog, packet, {"attempts": []}, [audit])["ranked"])

    def test_completed_comparisons_without_improvement_still_count_as_measured(self):
        def receipt(variant, commit, failures):
            return dict(attempt_id="x", schema_version=1, test_digest="a" * 64, baseline_commit="b", head_commit="h",
                        variant=variant, observed_commit=commit, exit=1 if failures else 0,
                        counts={"test": 1, "error": 0, "pass": 2 - failures, "fail": failures})

        for before, after in [(0, 0), (1, 1), (0, 2)]:
            with self.subTest(baseline_failures=before, candidate_failures=after):
                experiment = dict(baseline=receipt("baseline", "b", before), candidate=receipt("candidate", "h", after))
                record = dict(id="x", card_key="a", status="tabled", pr_number=1, factory_review_passed=True,
                              experiment_passed=False, head_commit="h", baseline_commit="b", experiment=experiment)
                totals = evaluate({"cards": []}, {"assessments": []}, {"attempts": [record]}, [])["lifetime"]
                self.assertEqual({"count": 0, "total": 1, "rate": 0.0}, totals["improved_per_comparison"])
                self.assertEqual(0, totals["unmeasured_attempts"])
                self.assertEqual(0, totals["adopted_per_attempt"]["count"])

    def test_measurement_and_adoption_require_paired_receipts_and_matching_head(self):
        common = dict(attempt_id="x", schema_version=1, test_digest="a" * 64, baseline_commit="b", head_commit="h")
        baseline = dict(common, variant="baseline", observed_commit="b", exit=1,
                        counts={"test": 1, "error": 0, "pass": 0, "fail": 1})
        candidate = dict(common, variant="candidate", observed_commit="h", exit=0,
                         counts={"test": 1, "error": 0, "pass": 1, "fail": 0})
        record = dict(id="x", card_key="a", status="adopted", adoption_head="h", merge_commit="m", pr_number=1,
                      factory_review_passed=True, experiment_passed=True, head_commit="h", baseline_commit="b",
                      experiment=dict(baseline=baseline, candidate=candidate))

        def lifetime():
            ledger = {"attempts": [record, dict(card_key="a", status="failed")]}
            return evaluate({"cards": []}, {"assessments": []}, ledger, [])["lifetime"]

        totals = lifetime()
        self.assertEqual((2, 1, 1), (totals["attempts"], totals["distinct_cards"], totals["unmeasured_attempts"]))
        self.assertEqual({"count": 1, "total": 2, "rate": 0.5}, totals["reviewed_pr_per_attempt"])
        self.assertEqual({"count": 1, "total": 2, "rate": 0.5}, totals["adopted_per_attempt"])
        self.assertEqual({"count": 1, "total": 1, "rate": 1.0}, totals["improved_per_comparison"])
        for invalid in [None, "bad", {"candidate": [1]}, {"baseline": baseline, "candidate": dict(candidate, counts=1)},
                        {"baseline": baseline, "candidate": dict(candidate, schema_version=True)}]:
            with self.subTest(invalid=invalid):
                prior = record["experiment"]
                record["experiment"] = invalid
                self.assertIsNone(lifetime()["improved_per_comparison"]["rate"])
                self.assertEqual(0, lifetime()["adopted_per_attempt"]["count"])
                record["experiment"] = prior
        for receipt, invalid_exit in [(baseline, 137), (candidate, 137), (baseline, 0), (candidate, 1)]:
            with self.subTest(variant=receipt["variant"], exit=invalid_exit):
                original_exit = receipt["exit"]
                receipt["exit"] = invalid_exit
                totals = lifetime()
                self.assertEqual(2, totals["unmeasured_attempts"])
                self.assertEqual(0, totals["improved_per_comparison"]["total"])
                self.assertEqual(0, totals["adopted_per_attempt"]["count"])
                receipt["exit"] = original_exit
        record["adoption_head"] = "changed"
        self.assertEqual(0, lifetime()["adopted_per_attempt"]["rate"])
        candidate["test_digest"] = "b" * 64
        self.assertIsNone(lifetime()["improved_per_comparison"]["rate"])
        self.assertEqual(2, lifetime()["unmeasured_attempts"])
