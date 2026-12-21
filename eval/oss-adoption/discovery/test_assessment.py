# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import hashlib
import io
import json
import tarfile
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock
from unittest.mock import patch

import assessment
from capabilities.interface import search
from capabilities.interface import snapshot
from contracts import validate

CONTENT = "(defn unique-implementation-integration-point [state] state)"


def rating() -> dict:
    return {"id": "idea", "disposition": "review", "priority": 1, "mode": "adapt_idea",
            "category": "problem_fix", "benefit": "Resume work safely", "rationale": "A concrete integration point", "effort": "small",
            "experiment": "Interrupt and resume a workflow", "uncertainties": "Static inspection only.",
            "irrelevant_matches": [], "evidence": [{"path": "source.clj", "anchor": CONTENT}]}


def public_archive(commit: str, files: dict[str, str]) -> bytes:
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as archive:
        for name, text in files.items():
            entry = tarfile.TarInfo(f"miniforge-{commit}/{name}")
            entry.size = len(text.encode())
            archive.addfile(entry, io.BytesIO(text.encode()))
    return buffer.getvalue()


class AssessmentTest(unittest.TestCase):
    def test_complete_repo_map_trace_shares_the_budget_with_distant_lexical_hits(self) -> None:
        path = "components/repo-index/src/ai/miniforge/repo_index/repo_map.clj"
        functions = [f"(defn repo-map-{n} [] nil)" for n in range(4)]
        form = '(defn generate [] "' + "x" * 1430 + '")'
        source = ("\n" + "; padding\n" * 230).join([*functions, form])
        files = {path: source}
        leads = search(files, {"card": ("Repository symbol map", "PageRank context")})
        trace = {"card": [{"path": path, "symbols": ["generate"]}]}
        shown = assessment.excerpts(files, leads, assessment.SOURCE_CHARS, trace)[path]
        self.assertLessEqual(len(shown), assessment.SOURCE_CHARS)
        self.assertTrue(assessment.defined(source, "generate", shown))
        for function in functions:
            self.assertIn(function, shown)
        exact = assessment.excerpts(files, leads, len(form), trace)[path]
        self.assertEqual(form, exact)
        coverage = assessment.lead_coverage(leads["card"], files, [], {path: exact})
        self.assertEqual("unresolved", coverage[0]["status"])
        seen = assessment.lead_coverage(leads["card"], files, [], {path: shown})
        self.assertEqual("inspected", seen[0]["status"])
        short = assessment.excerpts(files, leads, len(form) - 1, trace)[path]
        self.assertLess(len(short), len(form))
        self.assertFalse(assessment.defined(source, "generate", short))

    def test_incidental_mentions_do_not_resolve_an_unseen_alternative(self) -> None:
        path = "components/demo/src/check.clj"
        function = "(defn inspect-errors [xs] (remove nil? xs))"
        mention = "(defn other [] (inspect-errors []))"
        source = function + "\n" + "; other code\n" * 80 + mention
        matches = [{"path": path, "symbols": ["inspect-errors"]}]
        for shown in ("inspect-errors", mention, source[:100]):
            coverage = assessment.lead_coverage(matches, {path: source}, [], {path: shown})
            self.assertEqual("unresolved", coverage[0]["status"])
        coverage = assessment.lead_coverage(matches, {path: source}, [], {path: source[:300]})
        self.assertEqual("inspected", coverage[0]["status"])

    def test_trace_requires_the_complete_active_top_level_function(self) -> None:
        name = "format-gate-results-section"
        form = f"(defn- ^{{:stratum 0}} {name} [x] x)"
        for disabled in ("#_\n" + form, "(comment\n" + form + ")", '"example\n' + form + '\n"',
                         "(def doc \"example\n" + form + "\")", "'\n" + form, "(do\n" + form + ")",
                         "#?(:cljs\n" + form + ")", ";" + form, form + "\n" + form, form[:-1]):
            with self.subTest(disabled=disabled):
                self.assertFalse(assessment.defined(disabled, name, form))
        live = '(ns demo)\n(defn other [] [\\) ";" "x\\\"("]) ; )\n' + form
        self.assertTrue(assessment.defined(live, name, form))
        self.assertFalse(assessment.defined(live, name, form[:-2]))
        similar = form.replace(name, name + "-old") + "\n#_\n" + form
        self.assertFalse(assessment.defined(similar, name))

    def test_focused_inspection_keeps_all_alternatives_under_the_shared_file_limit(self) -> None:
        paths = [f"components/app/src/file{n}.clj" for n in range(7)]
        matches = [{"path": path, "symbols": ["example"]} for path in paths]
        client = Mock()
        brief = {"symbol_matches": {"card": matches[:3]}, "connected_definitions": {"card": matches[3:6]}}
        self.assertEqual(paths[:6], assessment.inspect_paths(client, brief, paths, "card"))
        client.ask.assert_not_called()
        brief["connected_definitions"]["card"] = matches[3:5]
        client.ask.return_value = {"files": [paths[5]], "why": "One more file"}
        self.assertEqual(paths[:6], assessment.inspect_paths(client, brief, paths, "card"))
        self.assertEqual(1, client.ask.call_args.args[2]["properties"]["files"]["maxItems"])
        for illegal in ([paths[5], paths[6]], ["outside.clj"]):
            client.ask.return_value = {"files": illegal, "why": "Invalid selection"}
            with self.assertRaises(ValueError):
                assessment.inspect_paths(client, brief, paths, "card")

    def test_focus_inspects_connected_definitions_without_granting_a_rank(self) -> None:
        producer = "components/gate/src/ai/miniforge/gate/lint/finding.clj"
        bridge = "components/agent/src/ai/miniforge/agent/implementer/prompt.clj"
        renderer = "components/agent/src/ai/miniforge/agent/gate_findings.clj"
        source = "(defn run-error [paths] {:files paths})"
        render = "(defn results->text [hits] (map :text hits))"
        lead = "components/example/src/repair.clj"
        files = {producer: source, bridge: "(defn- format-gate-results-section [x] (results->text x))",
                 renderer: "; padding\n" * 1000 + render, lead: "(defn lint-repair [errors] errors)"}
        card = {"id": "independent", "repo": "example/tool", "title": "Lint repair", "mechanism": "Render diagnostics",
                "commit": "b" * 40, "benefit": "example", "conditions": [], "baggage": [], "uncertainties": [], "evidence": []}
        metadata = json.dumps({"full_name": assessment.TARGET, "private": False, "default_branch": "main"}).encode()
        for case in ("review", "defer", "missing", "renamed", "unfocused"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                inputs = dict(files)
                if case == "missing":
                    del inputs[bridge]
                if case == "renamed":
                    inputs[bridge] = "; " + inputs[bridge] + "\n(defn different-symbol [x] x)"
                model_row = dict(rating(), id=card["id"], evidence=[{"path": producer, "anchor": source}])
                if case == "defer":
                    model_row.update(priority=0, disposition="defer")
                client = Mock()
                client.ask.side_effect = lambda task, data, schema, row=model_row: (
                    {"assessments": [row]} if "assessments" in schema["properties"]
                    else {"files": [producer, lead, renderer], "why": "Inspect selected files"})
                archive = public_archive("a" * 40, inputs)
                with patch.object(assessment, "fetch", side_effect=[metadata, archive]) as fetch:
                    packet = assessment.assess(Path(directory), Path(directory), [card], client,
                                               focus="" if case == "unfocused" else card["id"], target_sha="a" * 40)
                self.assertEqual(2, fetch.call_count)
                self.assertTrue(fetch.call_args.args[0].endswith("/tar.gz/" + "a" * 40))
                supplied = client.ask.call_args.args[1]["files"]
                self.assertLessEqual(len(supplied), 6)
                self.assertIn(render, supplied[renderer])
                self.assertIn(lead, supplied)
                self.assertIn(source, supplied[producer])
                row = packet["assessments"][0]
                self.assertEqual("review" if case == "review" else "defer", row["disposition"])
                self.assertEqual(1 if case == "review" else 0, row["priority"])
                self.assertEqual(case in {"missing", "renamed", "unfocused"}, bool(row["unresolved_definitions"]))

    def test_review_ranks_and_coverage_are_bounded(self):
        rows = [dict(rating(), id=str(i), priority=i + 1) for i in range(6)]
        cards = [{"id": str(i)} for i in range(6)]
        with self.assertRaisesRegex(ValueError, "at most five"):
            assessment.resolve(rows, cards, {"source.clj": CONTENT}, "a" * 40, {card["id"]: [] for card in cards})
        with self.assertRaises(ValueError):
            assessment.resolve([rating(), dict(rating(), id="other")], [{"id": "idea"}, {"id": "other"}],
                               {"source.clj": CONTENT}, "a" * 40, {"idea": [], "other": []})

    def test_product_and_upstream_citations_keep_their_own_provenance(self):
        upstream = {"path": "upstream.py", "anchor": "persist_checkpoint_before_transition()",
                    "kind": "implementation", "url": "https://example.test/pinned-upstream"}
        row = rating()
        row["evidence"].append({key: upstream[key] for key in ("path", "anchor")})
        result = assessment.resolve([row], [{"id": "idea", "evidence": [upstream]}],
                                    {"source.clj": CONTENT}, "a" * 40, {"idea": []})[0]
        self.assertEqual("review", result["disposition"])
        self.assertEqual([upstream], result["source_evidence"])
        self.assertEqual(["source.clj"], [ref["path"] for ref in result["evidence"]])
        self.assertIn("/miniforge/", result["evidence"][0]["url"])

    def test_nonactionable_or_unsupported_recommendations_are_deferred(self):
        cases = [dict(rating(), category="already_present"), dict(rating(), category="unknown"),
                 dict(rating(), mode="none"), dict(rating(), experiment="  "),
                 dict(rating(), evidence=[]),
                 dict(rating(), evidence=[{"path": "readme.md", "anchor": CONTENT}]),
                 dict(rating(), evidence=[{"path": "source.clj", "anchor": "invented implementation"}])]
        for row in cases:
            with self.subTest(row=row):
                result = assessment.resolve([row], [{"id": "idea"}],
                                            {"source.clj": CONTENT, "readme.md": CONTENT}, "a" * 40, {"idea": []})[0]
                self.assertEqual("defer", result["disposition"])
                self.assertIn("withheld", result["uncertainties"])
        valid = assessment.resolve([rating()], [{"id": "idea"}], {"source.clj": CONTENT}, "a" * 40, {"idea": []})[0]
        self.assertEqual("review", valid["disposition"])
        self.assertEqual("implementation", valid["evidence"][0]["kind"])

    def test_public_assessment_resolves_readme_case_and_keeps_source_evidence(self):
        card = {key: "example" for key in ("repo", "title", "mechanism", "benefit")}
        card.update(id="idea", commit="b" * 40, conditions=[], baggage=[], uncertainties=[],
                    evidence=[{"path": "upstream.py", "kind": "docs", "claim": "Documented mechanism", "anchor": CONTENT}])
        responses = [{"full_name": assessment.TARGET, "private": False, "default_branch": "main"},
                     {"sha": "a" * 40}]
        archive = public_archive("a" * 40, {"readme.md": "overview", "source.clj": CONTENT})
        client = Mock()
        validate({"assessments": [rating()]}, assessment.RATINGS)
        client.ask.side_effect = [{"files": ["source.clj"], "why": "Integration point"}, {"assessments": [rating()]}]
        with tempfile.TemporaryDirectory() as directory, patch.object(assessment, "fetch", side_effect=[json.dumps(r).encode() for r in responses] + [archive]) as fetch:
            root = Path(directory)
            packet = assessment.assess(root, root, [card], client)
        self.assertEqual("overview", client.ask.call_args_list[0].args[1]["readme"])
        self.assertTrue(fetch.call_args_list[-1].args[0].endswith("/tar.gz/" + "a" * 40))
        self.assertFalse(fetch.call_args_list[-1].kwargs["retain"])
        self.assertEqual("review", packet["assessments"][0]["disposition"])
        self.assertEqual(card["commit"], packet["assessments"][0]["source_commit"])
        for call in client.ask.call_args_list:
            supplied = call.args[1]["cards"][0]
            self.assertEqual(card["commit"], supplied["commit"])
            self.assertEqual("docs", supplied["evidence"][0]["kind"])
            self.assertEqual(CONTENT, supplied["evidence"][0]["anchor"])

    def test_pinned_snapshot_refuses_other_roots_and_oversized_expansion(self):
        archive = public_archive("a" * 40, {"source.clj": CONTENT})
        with self.assertRaises(ValueError):
            snapshot(archive, "b" * 40)
        with patch("capabilities.interface.EXPANDED_BYTES", 1), self.assertRaises(ValueError):
            snapshot(archive, "a" * 40)

    def test_search_recovers_sibling_implementation_and_dependency(self):
        graph = "components/dag/src/graph.clj"
        kahn = "components/dag/src/kahn.clj"
        files = {graph: "(defn predecessors [nodes] nodes)",
                 kahn: "(ns ai.miniforge.kahn (:require [ai.miniforge.graph])) (defn sort! [] :cycle-detected)",
                 "components/dag/test/test.clj": "(defn detect-cycle [] :cycle-detected)"}
        hits = search(files, {"idea": ("Detect workflow cycles", "graph traversal")})["idea"]
        self.assertEqual([kahn], [hit["path"] for hit in hits])
        self.assertIn("cycle-detected", hits[0]["symbols"])
        self.assertIn("ai.miniforge.graph", hits[0]["symbols"])

    def test_review_cannot_skip_a_sibling_implementation(self):
        graph, kahn = "components/dag/src/graph.clj", "components/dag/src/kahn.clj"
        commit = "a" * 40
        helper = "(defn predecessors [nodes] nodes)"
        archive = public_archive(commit, {graph: helper, kahn: "(defn sort! [] :cycle-detected)"})
        card = dict(id="idea", repo="example/test", title="Detect workflow cycles", mechanism="graph traversal",
                    commit="b" * 40, benefit="example", conditions=[], baggage=[], uncertainties=[], evidence=[])
        responses = [json.dumps(dict(full_name=assessment.TARGET, private=False, default_branch="main")),
                     json.dumps(dict(sha=commit)), archive]
        for paths, expected, status in [([graph], "defer", "unresolved"), ([graph, kahn], "review", "inspected")]:
            row = dict(rating(), category="gap", evidence=[dict(path=graph, anchor=helper)])
            client = Mock()
            client.ask.side_effect = [dict(files=paths, why="check graph"), dict(assessments=[row])]
            with self.subTest(paths=paths), tempfile.TemporaryDirectory() as directory, \
                    patch.object(assessment, "fetch", side_effect=responses):
                packet = assessment.assess(Path(directory), Path(directory), [card], client)
                result = packet["assessments"][0]
                self.assertEqual(expected, result["disposition"])
                self.assertEqual(0 if expected == "defer" else 1, result["priority"])
                self.assertEqual([dict(path=kahn, status=status)], result["lead_coverage"])

    def test_lexical_exclusions_require_a_single_reason_per_card_and_path(self):
        reason = "This cycle counts billing periods, unrelated to graph traversal."
        exclusion = dict(path="billing.clj", reason=reason)
        match = dict(path="billing.clj", symbols=["billing-cycle"])
        leads = {"idea": [match], "other": [match]}
        for invalid in [[], [dict(exclusion, reason="  ")], [dict(exclusion, path="wrong.clj")], [exclusion] * 2]:
            with self.subTest(invalid=invalid):
                rows = [dict(rating(), irrelevant_matches=[exclusion]),
                        dict(rating(), id="other", priority=2, irrelevant_matches=invalid)]
                validate({"assessments": rows}, assessment.RATINGS)
                kept, deferred = assessment.resolve(rows, [{"id": key} for key in leads],
                                                     {"source.clj": CONTENT}, "a" * 40, leads)
                self.assertEqual("review", kept["disposition"])
                self.assertEqual([dict(exclusion, status="irrelevant")], kept["lead_coverage"])
                self.assertEqual("defer", deferred["disposition"])
                self.assertIn("unexamined", deferred["uncertainties"])

    def test_inspection_reaches_distant_hits_and_keeps_original_coordinates(self):
        path = "components/dag/src/graph.clj"
        registry = "components/dag/resources/registry.edn"
        config = "{:runtime/default :container}"
        padding = "; filler\n" * 1000
        definition = "(defn detect-cycle [graph] (visit graph))"
        dependency = "ai.miniforge.graph"
        source = "(ns ai.miniforge.dag (:require [ai.miniforge.graph]))\n" + padding + definition
        archive = public_archive("a" * 40, {path: source, registry: config})
        card = dict(id="idea", repo="example/test", title="Detect cycles", mechanism="graph",
                    commit="b" * 40, benefit="example", conditions=[], baggage=[], uncertainties=[], evidence=[])
        responses = [json.dumps(dict(full_name=assessment.TARGET, private=False, default_branch="main")),
                     json.dumps(dict(sha="a" * 40)), archive]
        row = dict(rating(), evidence=[dict(path=path, anchor=definition), dict(path=registry, anchor=config)])
        client = Mock()
        client.ask.side_effect = [dict(files=[path, registry], why="check both"), dict(assessments=[row])]
        with tempfile.TemporaryDirectory() as directory, patch.object(assessment, "fetch", side_effect=responses):
            packet = assessment.assess(Path(directory), Path(directory), [card], client)
        self.assertIn(registry, client.ask.call_args_list[0].args[1]["paths"])
        files = client.ask.call_args_list[1].args[1]["files"]
        self.assertIn(definition, files[path])
        self.assertIn(dependency, files[path])
        self.assertLessEqual(len(files[path]), assessment.SOURCE_CHARS)
        self.assertEqual(config, files[registry])
        ref, data = packet["assessments"][0]["evidence"]
        self.assertTrue(ref["url"].endswith("#L1002"))
        self.assertEqual(hashlib.sha256(source.encode()).hexdigest(), ref["sha256"])
        self.assertEqual("implementation", data["kind"])

    def test_retry_keyword_leads_keep_aliases_and_dotted_namespaces(self):
        path = "components/example/src/status.clj"
        for keyword in ("::retry", "::publication/retry", ":anomaly.llm/retry-after-ms", "::p/retry"):
            with self.subTest(keyword=keyword):
                files = {path: "(case outcome " + keyword + " :pending :done)"}
                matches = search(files, {"idea": ("Retry", "backoff")})
                self.assertEqual([dict(path=path, symbols=[keyword.lstrip(":")])], matches["idea"])

    def test_only_clojure_enters_the_index(self):
        files = {"bases/web/src/site.ts": "const tag = ':cycle-detected'",
                 "components/dag/src/config.edn": "{:cycle-detected true}"}
        self.assertEqual(files, snapshot(public_archive("a" * 40, files), "a" * 40))
        self.assertEqual([], search(files, {"idea": ("Detect cycles", "graph")})["idea"])
