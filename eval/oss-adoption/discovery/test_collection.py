# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Offline collection contracts; no upstream code is executed."""
from __future__ import annotations

import base64
import contextlib
import hashlib
import io
import json
import os
import runpy
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import collect
import intake
from verify import unique_anchor, verify


class CollectionTest(unittest.TestCase):
    def test_pinned_archive_uses_the_smaller_of_source_and_remaining_limits(self) -> None:
        url = "https://codeload.github.com/sample/project/tar.gz/" + "a" * 40
        for spent, cap in [(0, 18_000_000), (15_598_759, 16_401_241), (31_999_996, 4)]:
            with self.subTest(spent=spent), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                log = root / "requests.jsonl"
                log.write_text(json.dumps({"run": "test", "bytes": spent}) + "\n")

                def download(command: list[str], **kwargs: object) -> collect.subprocess.CompletedProcess[str]:
                    Path(command[command.index("--output") + 1]).write_bytes(b"data")
                    return collect.subprocess.CompletedProcess(command, 0)

                with patch.dict(os.environ, OSS_DISCOVERY_RUN="test"), patch.object(collect.time, "sleep"), \
                        patch.object(collect.subprocess, "run", side_effect=download) as request:
                    self.assertEqual(b"data", collect.fetch(url, root, 18_000_000, retain=False))
                    command = request.call_args.args[0]
                    self.assertEqual(str(cap), command[command.index("--max-filesize") + 1])
                self.assertEqual(4, json.loads(log.read_text().splitlines()[-1])["bytes"])
                self.assertEqual([log], list(root.iterdir()))

    def test_budget_refusal_discards_the_archive_without_pausing_the_host(self) -> None:
        url = "https://codeload.github.com/sample/project/tar.gz/" + "a" * 40
        for code, content in [(63, b""), (56, b"data"), (0, b"overshoot")]:
            with self.subTest(code=code), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                log = root / "requests.jsonl"
                log.write_text(json.dumps({"run": "test", "bytes": 31_999_996}) + "\n")

                def refuse(command: list[str], *, data: bytes = content, status: int = code,
                           **kwargs: object) -> collect.subprocess.CompletedProcess[str]:
                    Path(command[command.index("--dump-header") + 1]).write_text("HTTP/2 200\r\n")
                    Path(command[command.index("--output") + 1]).write_bytes(data)
                    message = "Exceeded the maximum allowed file size"
                    return collect.subprocess.CompletedProcess(command, status, stderr=message)

                with patch.dict(os.environ, OSS_DISCOVERY_RUN="test"), patch.object(collect.time, "sleep"), \
                        patch.object(collect.subprocess, "run", side_effect=refuse) as request, \
                        self.assertRaisesRegex(RuntimeError, "budget exhausted"):
                    collect.fetch(url, root, 8, retain=False)
                request.assert_called_once()
                last = json.loads(log.read_text().splitlines()[-1])
                self.assertEqual(("budget", len(content)), (last["status"], last["bytes"]))
                self.assertEqual([log], list(root.iterdir()))

    def test_only_uncached_pinned_archives_can_use_the_remaining_allowance(self) -> None:
        url = "https://codeload.github.com/sample/project/tar.gz/" + "a" * 40
        for count, spent, retain, source in [(100, 0, False, url), (1, 32_000_000, False, url),
                                             (1, 31_999_999, True, url), (1, 31_999_999, False, url[:-1])]:
            with self.subTest(count=count, source=source), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "requests.jsonl").write_text((json.dumps({"run": "test", "bytes": spent}) + "\n") * count)
                with patch.dict(os.environ, OSS_DISCOVERY_RUN="test"), patch.object(collect.subprocess, "run") as request, \
                        self.assertRaisesRegex(RuntimeError, "budget exhausted"):
                    collect.fetch(source, root, 8, retain=retain)
                request.assert_not_called()

    def test_tight_archive_budget_does_not_hide_a_rate_limit(self) -> None:
        url = "https://codeload.github.com/sample/project/tar.gz/" + "a" * 40
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "requests.jsonl").write_text(json.dumps({"run": "test", "bytes": 31_999_996}) + "\n")

            def limited(command: list[str], **kwargs: object) -> collect.subprocess.CompletedProcess[str]:
                Path(command[command.index("--dump-header") + 1]).write_text("HTTP/2 429\r\n")
                return collect.subprocess.CompletedProcess(command, 63, stderr="rate limited")

            with patch.dict(os.environ, OSS_DISCOVERY_RUN="test"), patch.object(collect.time, "sleep"), \
                    patch.object(collect.subprocess, "run", side_effect=limited), \
                    self.assertRaisesRegex(RuntimeError, "Pause before retrying"):
                collect.fetch(url, root, 8, retain=False)
            self.assertTrue((root / "deferred-until.json").exists())

    def test_oversized_tree_defers_only_its_revision_and_preserves_the_byte_budget(self) -> None:
        revision = "a" * 40
        repo, neighbor = "sample/large", "sample/other"
        url = f"https://api.github.com/repos/{repo}/git/trees/{revision}?recursive=1"
        key = hashlib.sha256(url.encode()).hexdigest()
        for code, partial in [(63, b""), (63, b"incomplete"), (56, b"")]:
            with self.subTest(code=code, partial=partial), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / (key + ".pending")).write_bytes(b"previous transfer")
                selection, pins = root / "selection.json", root / "pins.json"
                collect.write_json(selection, [{"repo": repo}, {"repo": neighbor}])
                collect.write_json(pins, {"sources": [{"repo": name, "commit": revision} for name in (repo, neighbor)]})
                collect.write_json(root / "sample_other.pin.json",
                                   {"repo": neighbor, "commit": revision, "license": "MIT", "description": "other",
                                    "paths": ["README.md"], "readme_path": "README.md", "readme": "ok", "tree_truncated": False})

                def download(command, *, partial=partial, code=code, **kwargs):
                    Path(command[command.index("--dump-header") + 1]).write_text("HTTP/2 200\r\n")
                    pending = Path(command[command.index("--output") + 1])
                    if command[-1] == url:
                        self.assertEqual("8000000", command[command.index("--max-filesize") + 1])
                        if partial:
                            pending.write_bytes(partial)
                        return collect.subprocess.CompletedProcess(command, code, stderr="Maximum file size exceeded")
                    self.assertEqual(f"https://api.github.com/repos/{repo}", command[-1])
                    pending.write_text(json.dumps({"full_name": repo, "default_branch": "main", "license": {"spdx_id": "MIT"}}))
                    return collect.subprocess.CompletedProcess(command, 0)

                with patch.object(collect.subprocess, "run", side_effect=download) as request, \
                        patch.object(collect.time, "sleep"), patch.object(collect.time, "time", return_value=10000):
                    for _ in range(2):
                        collect.prepare(root, pins, selection)
                    self.assertEqual(2, request.call_count)
                inputs = json.loads((root / "public-inputs.json").read_text())
                self.assertEqual([neighbor], [entry["repo"] for entry in inputs])
                for name in (key, key + ".pending", "deferred-until.json", "sample_large.pin.json"):
                    self.assertFalse((root / name).exists())
                rows = [json.loads(line) for line in (root / "requests.jsonl").read_text().splitlines()]
                self.assertEqual([(url, len(partial), "oversized")],
                                 [(r["url"], r["bytes"], r["status"]) for r in rows if r["url"] == url])
                deferred = json.loads((root / "unavailable.json").read_text())[key]
                self.assertEqual(86400, deferred["until"] - rows[-1]["at"])

    def test_streamed_tree_limit_requires_a_size_diagnostic_and_expires_per_revision(self) -> None:
        tree = "https://api.github.com/repos/sample/large/git/trees/" + "a" * 40 + "?recursive=1"
        other = tree.replace("a" * 40, "b" * 40)
        with tempfile.TemporaryDirectory() as directory, patch.object(collect.time, "sleep"), \
                patch.object(collect.time, "time", return_value=10000) as now:
            root = Path(directory)

            def download(command, **kwargs):
                Path(command[command.index("--dump-header") + 1]).write_text("HTTP/2 200\r\n")
                pending = Path(command[command.index("--output") + 1])
                if command[-1] == tree and now.return_value == 10000:
                    pending.write_bytes(b"1234")
                    message = "curl: (56) Exceeded the maximum allowed file size (4) with 4 bytes"
                    return collect.subprocess.CompletedProcess(command, 56, stderr=message)
                pending.write_bytes(b"ok")
                return collect.subprocess.CompletedProcess(command, 0)

            with patch.object(collect.subprocess, "run", side_effect=download) as request:
                with self.assertRaises(collect.SourceUnavailable):
                    collect.fetch(tree, root, limit=4)
                self.assertEqual(b"ok", collect.fetch(other, root, limit=4))
                now.return_value += 86400
                self.assertEqual(b"ok", collect.fetch(tree, root, limit=4))
                self.assertEqual(3, request.call_count)

    def test_size_exception_does_not_hide_rate_limits_timeouts_or_other_download_failures(self) -> None:
        tree = "https://api.github.com/repos/sample/large/git/trees/" + "a" * 40 + "?recursive=1"
        for url, status, code in [(tree, 429, 63), (tree, 200, 28), (tree, 200, 56),
                                  ("https://api.github.com/repos/r/s", 200, 63)]:
            with self.subTest(url=url, status=status, code=code), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)

                def fail(command, *, status=status, code=code, **kwargs):
                    Path(command[command.index("--dump-header") + 1]).write_text(f"HTTP/2 {status}\r\n")
                    Path(command[command.index("--output") + 1]).write_bytes(b"1234")
                    return collect.subprocess.CompletedProcess(command, code, stderr="failure")

                with patch.object(collect.subprocess, "run", side_effect=fail), patch.object(collect.time, "sleep"), \
                        self.assertRaisesRegex(RuntimeError, "Pause before retrying"):
                    collect.fetch(url, root, limit=4)
                self.assertTrue((root / "deferred-until.json").exists())
                self.assertFalse((root / "unavailable.json").exists())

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
