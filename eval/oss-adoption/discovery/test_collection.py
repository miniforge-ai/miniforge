# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Offline collection contracts; no upstream code is executed."""
from __future__ import annotations

import hashlib
import base64
import contextlib
import io
import json
import os
import runpy
import sys
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import collect
import intake
from verify import verify
from verify import unique_anchor


class CollectionTest(unittest.TestCase):
    def test_overlapping_anchor_matches_are_ambiguous(self):
        self.assertFalse(unique_anchor("a" * 21, "a" * 20))
        self.assertTrue(unique_anchor("b" + "a" * 20 + "c", "a" * 20))
        self.assertFalse(unique_anchor("a" * 20, "a" * 19))

    def test_missing_source_is_deferred_without_pausing_other_repositories(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            missing, available = "https://api.github.com/repos/missing/repo", "https://api.github.com/repos/available/repo"
            (root / hashlib.sha256(missing.encode()).hexdigest()).write_bytes(b"stale metadata")
            (root / "requests.jsonl").write_text(json.dumps({"url": missing, "at": 1, "bytes": 14, "run": "prior"}) + "\n")
            def download(command, **kwargs):
                headers = Path(command[command.index("--dump-header") + 1])
                output = Path(command[command.index("--output") + 1])
                absent = command[-1] == missing
                headers.write_text("HTTP/2 404\r\n" if absent else "HTTP/2 200\r\n")
                if not absent:
                    output.write_bytes(b"ok")
                return type("Response", (), {"returncode": 22 if absent else 0, "stderr": "not found"})()
            with patch.object(collect.subprocess, "run", side_effect=download) as request, patch.object(collect.time, "sleep"):
                for _ in range(2):
                    with self.assertRaises(collect.SourceUnavailable):
                        collect.fetch(missing, root, max_age=86400)
                self.assertEqual(b"ok", collect.fetch(available, root, retain=False))
                self.assertFalse((root / hashlib.sha256(available.encode()).hexdigest()).exists())
                self.assertEqual(2, json.loads((root / "requests.jsonl").read_text().splitlines()[-1])["bytes"])
                self.assertEqual(2, request.call_count)
            self.assertFalse((root / "deferred-until.json").exists())

    def test_collection_cli_requires_a_shared_batch_identifier_before_requests(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {}, clear=True), \
             patch.object(sys, "argv", ["collect.py", "prepare", directory]), \
             patch.object(collect.subprocess, "run", side_effect=AssertionError("Unexpected request")), \
             contextlib.redirect_stderr(io.StringIO()) as errors:
            with self.assertRaises(SystemExit) as status:
                runpy.run_path(str(Path(collect.__file__)), run_name="__main__")
            self.assertEqual(2, status.exception.code)
            self.assertIn("OSS_DISCOVERY_RUN", errors.getvalue())

    def test_license_filter_precedes_tree_and_content_fetches(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "selection.json", [{"repo": "example/repo"}])
            with patch.object(collect, "fetch", return_value=b'{"license":{"spdx_id":"GPL-3.0"}}') as fetch:
                collect.prepare(root, selection=root / "selection.json")
            self.assertEqual(1, fetch.call_count)
            self.assertEqual([], json.loads((root / "public-inputs.json").read_text()))

    def test_mutable_cache_age_survives_a_fresh_git_checkout(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            url = "https://api.github.com/example"
            saved = root / hashlib.sha256(url.encode()).hexdigest()
            saved.write_bytes(b"old metadata")
            collect.write_json(root / "deferred-until.json", {"until": 0})
            (root / "requests.jsonl").write_text(json.dumps({"url": url, "at": 1, "bytes": 12}) + "\n")
            def download(*args, **kwargs):
                saved.with_suffix(".pending").write_bytes(b"new metadata")
                return type("Response", (), {"returncode": 0})()
            with patch.object(collect.subprocess, "run", side_effect=download) as request, patch.object(collect.time, "sleep"):
                self.assertEqual(b"new metadata", collect.fetch(url, root, max_age=86400))
                self.assertEqual(1, request.call_count)
            os.utime(saved, (0, 0))
            with patch.object(collect.subprocess, "run", side_effect=AssertionError("Unnecessary revisit")):
                self.assertEqual(b"new metadata", collect.fetch(url, root, max_age=86400))

    def test_duplicate_repository_rows_are_rejected_before_collection(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "selection.json", [{"repo": "Example/Repo"}, {"repo": "example/repo"}])
            collect.write_json(root / "plan.json", {"repositories": [{"repo": "example/repo"}, {"repo": "example/repo"}]})
            with patch.object(collect, "fetch", side_effect=AssertionError("Unexpected request")):
                with self.assertRaisesRegex(ValueError, "distinct repositories"):
                    collect.prepare(root, selection=root / "selection.json")
                with self.assertRaisesRegex(ValueError, "once per acquisition"):
                    collect.inspect_selected(root, root / "plan.json")

    def test_repository_casing_keeps_the_requested_pin_and_cache_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            revision = "a" * 40
            collect.write_json(root / "selection.json", [{"repo": "missing/repo"}, {"repo": "Example/Repo"}])
            collect.write_json(root / "pins.json", {"sources": [{"repo": "Example/Repo", "commit": revision}]})
            metadata = {"full_name": "example/repo", "id": 1, "default_branch": "main",
                        "license": {"spdx_id": "MIT"}, "description": "example"}
            tree = {"tree": [{"path": p, "type": "blob"} for p in ("README.rst", "LICENSE", "NOTICE", "source.py")]}
            def request(url, *args, **kwargs):
                if "missing/repo" in url:
                    raise collect.SourceUnavailable(url)
                if url.endswith("/repos/Example/Repo"):
                    return json.dumps(metadata).encode()
                if "/license?ref=" in url:
                    return json.dumps({"path": "LICENSE", "license": {"spdx_id": "Apache-2.0"},
                                       "content": base64.b64encode(b"Apache License Version 2.0").decode()}).encode()
                self.assertIn("/git/trees/" + revision, url)
                return json.dumps(tree).encode()
            def source(repo, commit, path, cache):
                self.assertEqual(("Example/Repo", revision), (repo, commit))
                return "Permission is hereby granted" if path == "LICENSE" else "example implementation source text"
            with patch.object(collect, "fetch", side_effect=request), patch.object(collect, "raw", side_effect=source):
                collect.prepare(root, root / "pins.json", root / "selection.json")
                collect.write_json(root / "plan.json", {"repositories": [{"repo": "Example/Repo", "files": ["source.py"]}]})
                collect.inspect_selected(root, root / "plan.json")
            entry = json.loads((root / "public-evidence.json").read_text())[0]
            self.assertEqual(("Example/Repo", revision), (entry["repo"], entry["commit"]))
            pin = json.loads((root / "Example_Repo.pin.json").read_text())
            self.assertEqual("README.rst", pin["readme_path"])
            self.assertEqual("Apache-2.0", pin["license"])
            self.assertIn(revision, pin["license_detection_url"])
            self.assertEqual("example implementation source text", pin["attribution_notice"])

    def test_mutable_or_abbreviated_pins_are_rejected_before_requests(self):
        for revision in ("main", "abc123", "v1.0", "a" * 39):
            with self.assertRaisesRegex(ValueError, "commit SHAs"):
                collect.require_sha(revision)
        self.assertEqual("a" * 40, collect.require_sha("a" * 40))

    def test_revision_mismatch_is_rejected_before_a_source_request(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "public-inputs.json", [{"repo": "test/repo", "commit": "old"}])
            collect.write_json(root / "test_repo.pin.json", {"repo": "test/repo", "commit": "new"})
            collect.write_json(root / "plan.json", {"repositories": [{"repo": "test/repo", "files": []}]})
            with patch.object(collect, "raw") as request:
                with self.assertRaisesRegex(ValueError, "revisions differ"):
                    collect.inspect_selected(root, root / "plan.json")
                request.assert_not_called()

    def test_uncached_local_request_starts_a_new_batch_budget(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {}, clear=True):
            root = Path(directory)
            (root / "requests.jsonl").write_text(json.dumps({"run": "local", "bytes": 32_000_000}) + "\n")
            def download(*args, **kwargs):
                (root / (hashlib.sha256(b"https://api.github.com/example").hexdigest() + ".pending")).write_bytes(b"ok")
                return type("Response", (), {"returncode": 0})()
            with patch.object(collect.subprocess, "run", side_effect=download), patch.object(collect.time, "sleep"):
                self.assertEqual(b"ok", collect.fetch("https://api.github.com/example", root))
            self.assertNotEqual("local", os.environ["OSS_DISCOVERY_RUN"])

    def test_crlf_source_digest_is_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            content = "def explicit_contract_with_long_unique_name():\r\n    pass\r\n"
            (root / "source.py").write_bytes(content.encode())
            collect.write_json(root / "public-evidence.json", [{"repo": "test/repo", "commit": "a" * 40, "license": "MIT",
                "source_files": [{"path": "source.py", "local_path": str(root / "source.py"),
                                  "sha256": hashlib.sha256(content.encode()).hexdigest()}]}])
            card = {key: "test" for key in ("id", "repo", "commit", "title", "mechanism", "benefit")}
            card.update(repo="test/repo", commit="a" * 40, conditions=[], baggage=[], uncertainties=[],
                        evidence=[{"path": "source.py", "kind": "implementation", "claim": "source function",
                                   "anchor": content.rstrip()}])
            collect.write_json(root / "proposals.json", {"cards": [card]})
            verify(root, root / "proposals.json", root / "catalog.json")
            self.assertEqual(hashlib.sha256(content.encode()).hexdigest(),
                             json.loads((root / "catalog.json").read_text())["cards"][0]["evidence"][0]["source_sha256"])

    def test_public_license_filter_and_rotation(self):
        row = {"full_name": "new/repo", "id": 9, "license": {"spdx_id": "MIT"}}
        self.assertTrue(intake.eligible(row))
        for field in ("private", "fork", "archived", "disabled"):
            self.assertFalse(intake.eligible(dict(row, **{field: True})))
        self.assertFalse(intake.eligible(dict(row, license={"spdx_id": "GPL-3.0"})))
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "intake.json", {"round": 1, "visits": {"old/repo": 1}})
            with patch.object(intake, "fetch", return_value=json.dumps({"items": [row, dict(row, full_name="OLD/REPO")]}).encode()):
                output = root / "output"
                output.mkdir()
                path = intake.shortlist(root, output)
            self.assertEqual(["new/repo", "old/repo"], [r["repo"] for r in json.loads(path.read_text())])
            self.assertEqual(1, json.loads((root / "intake.json").read_text())["round"])
            self.assertEqual(2, json.loads((output / "next-intake.json").read_text())["round"])

    def test_pin_replay_makes_no_requests(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "selection.json", [{"repo": "test/repo"}])
            collect.write_json(root / "test_repo.pin.json", {"repo": "test/repo", "commit": "a" * 40,
                "license": "MIT", "description": "test", "paths": ["README.md"],
                "readme_path": "README.md", "readme": "readme", "tree_truncated": False})
            collect.write_json(root / "pins.json", {"sources": [{"repo": "test/repo", "commit": "a" * 40}]})
            with patch.object(collect, "fetch", side_effect=AssertionError("Unexpected request")):
                collect.prepare(root, root / "pins.json", root / "selection.json")

    def test_fabricated_citation_blocks_publication(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source.py"
            content = "def explicit_contract_with_long_unique_name(): pass\n"
            source.write_text(content)
            collect.write_json(root / "public-evidence.json", [{"repo": "test/repo", "commit": "a" * 40,
                "license": "MIT", "source_files": [{"path": "source.py", "local_path": str(source),
                "sha256": hashlib.sha256(content.encode()).hexdigest()}]}])
            card = {key: "test" for key in ("id", "repo", "commit", "title", "mechanism", "benefit")}
            card.update(repo="test/repo", commit="a" * 40, conditions=[], baggage=[], uncertainties=[],
                        evidence=[{"path": "source.py", "kind": "implementation", "claim": "test",
                                   "anchor": "this fabricated behavior is absent"}])
            collect.write_json(root / "proposals.json", {"cards": [card]})
            with self.assertRaisesRegex(ValueError, "unambiguous match"):
                verify(root, root / "proposals.json", root / "catalog.json")
            self.assertFalse((root / "catalog.json").exists())
