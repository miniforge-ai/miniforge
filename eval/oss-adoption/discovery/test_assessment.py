# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock
from unittest.mock import patch

import assessment
from contracts import validate

CONTENT = "(defn unique-implementation-integration-point [state] state)"


def rating() -> dict:
    return {"id": "idea", "disposition": "review", "priority": 1, "mode": "adapt_idea",
            "category": "problem_fix", "benefit": "Resume work safely", "rationale": "A concrete integration point", "effort": "small",
            "experiment": "Interrupt and resume a workflow", "uncertainties": "Static inspection only.",
            "evidence": [{"path": "source.clj", "anchor": CONTENT}]}


class AssessmentTest(unittest.TestCase):
    def test_review_ranks_and_coverage_are_bounded(self):
        rows = [dict(rating(), id=str(i), priority=i + 1) for i in range(6)]
        cards = [{"id": str(i)} for i in range(6)]
        with self.assertRaisesRegex(ValueError, "at most five"):
            assessment.resolve(rows, cards, {"source.clj": CONTENT}, "a" * 40)
        with self.assertRaises(ValueError):
            assessment.resolve([rating(), dict(rating(), id="other")], [{"id": "idea"}, {"id": "other"}], {"source.clj": CONTENT}, "a" * 40)

    def test_product_and_upstream_citations_keep_their_own_provenance(self):
        upstream = {"path": "upstream.py", "anchor": "persist_checkpoint_before_transition()",
                    "kind": "implementation", "url": "https://example.test/pinned-upstream"}
        row = rating()
        row["evidence"].append({key: upstream[key] for key in ("path", "anchor")})
        result = assessment.resolve([row], [{"id": "idea", "evidence": [upstream]}], {"source.clj": CONTENT}, "a" * 40)[0]
        self.assertEqual("review", result["disposition"])
        self.assertEqual([upstream], result["source_evidence"])
        self.assertEqual(["source.clj"], [ref["path"] for ref in result["evidence"]])
        self.assertIn("/miniforge/", result["evidence"][0]["url"])

    def test_nonactionable_or_unsupported_recommendations_are_deferred(self):
        cases = [dict(rating(), mode="none"), dict(rating(), experiment="  "),
                 dict(rating(), evidence=[]),
                 dict(rating(), evidence=[{"path": "readme.md", "anchor": CONTENT}]),
                 dict(rating(), evidence=[{"path": "source.clj", "anchor": "invented implementation"}])]
        for row in cases:
            with self.subTest(row=row):
                result = assessment.resolve([row], [{"id": "idea"}],
                                            {"source.clj": CONTENT, "readme.md": CONTENT}, "a" * 40)[0]
                self.assertEqual("defer", result["disposition"])
                self.assertIn("withheld", result["uncertainties"])
        valid = assessment.resolve([rating()], [{"id": "idea"}], {"source.clj": CONTENT}, "a" * 40)[0]
        self.assertEqual("review", valid["disposition"])
        self.assertEqual("implementation", valid["evidence"][0]["kind"])

    def test_public_assessment_resolves_readme_case_and_keeps_source_evidence(self):
        card = {key: "example" for key in ("repo", "title", "mechanism", "benefit")}
        card.update(id="idea", commit="b" * 40, conditions=[], baggage=[], uncertainties=[],
                    evidence=[{"path": "upstream.py", "kind": "docs", "claim": "Documented mechanism", "anchor": CONTENT}])
        responses = [{"full_name": assessment.TARGET, "private": False, "default_branch": "main"},
                     {"sha": "a" * 40}, {"tree": [{"type": "blob", "path": path} for path in ("readme.md", "source.clj")]}]
        client = Mock()
        validate({"assessments": [rating()]}, assessment.RATINGS)
        client.ask.side_effect = [{"files": ["source.clj"], "why": "Integration point"}, {"assessments": [rating()]}]
        with tempfile.TemporaryDirectory() as directory, patch.object(assessment, "fetch", side_effect=[json.dumps(r).encode() for r in responses]), \
                patch.object(assessment, "raw", return_value=CONTENT) as raw:
            root = Path(directory)
            packet = assessment.assess(root, root, [card], client)
        self.assertEqual("readme.md", raw.call_args_list[0].args[2])
        self.assertEqual("review", packet["assessments"][0]["disposition"])
        self.assertEqual(card["commit"], packet["assessments"][0]["source_commit"])
        for call in client.ask.call_args_list:
            supplied = call.args[1]["cards"][0]
            self.assertEqual(card["commit"], supplied["commit"])
            self.assertEqual("docs", supplied["evidence"][0]["kind"])
            self.assertEqual(CONTENT, supplied["evidence"][0]["anchor"])
