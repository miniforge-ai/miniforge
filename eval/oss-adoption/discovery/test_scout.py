# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Exercise checkpoint, evidence, and untrusted-output boundaries offline."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

import collect
import scout
from verify import verify


class ScoutTest(unittest.TestCase):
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

    def test_openai_credential_is_not_used_as_an_openrouter_fallback(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(
                os.environ, {"OPENAI_API_KEY": "wrong-provider"}, clear=True):
            with patch.object(scout, "urlopen") as request:
                with self.assertRaisesRegex(RuntimeError, "Set OPENROUTER_API_KEY"):
                    scout.Model(Path(directory), "test/model").ask("select", {}, scout.PLAN)
                request.assert_not_called()

    def test_model_checkpoints_completed_calls_and_stops_uncertain_retries(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-only"}):
            cache = Path(directory)
            response = {"id": "test", "status": "completed", "usage": {"total_tokens": 7},
                        "output": [{"type": "message", "content": [{"type": "output_text",
                                     "text": '{"files": [], "why": "Insufficient evidence"}'}]}]}
            with patch.object(scout, "urlopen", return_value=contextlib.nullcontext(
                    io.BytesIO(json.dumps(response).encode()))) as request:
                first = scout.Model(cache, "test-model").ask("select", {}, scout.PLAN)
                self.assertEqual(first, scout.Model(cache, "test-model").ask("select", {}, scout.PLAN))
                self.assertEqual(1, request.call_count)
                payload = json.loads(request.call_args.args[0].data)
                self.assertEqual("https://openrouter.ai/api/v1/responses", request.call_args.args[0].full_url)
                self.assertEqual("Bearer test-only", request.call_args.args[0].get_header("Authorization"))
                self.assertEqual({"require_parameters": True}, payload["provider"])
                self.assertTrue(payload["text"]["format"]["strict"])
                self.assertFalse(payload["store"])
                self.assertNotIn("tools", payload)
            with patch.object(scout, "urlopen", side_effect=HTTPError("test", 429, "limited", {}, None)) as request:
                with self.assertRaisesRegex(RuntimeError, "HTTP 429"):
                    scout.Model(cache, "test-model").ask("different request", {}, scout.PLAN)
                with self.assertRaisesRegex(RuntimeError, "paused"):
                    scout.Model(cache, "test-model").ask("different request", {}, scout.PLAN)
                self.assertEqual(1, request.call_count)

    def test_lost_model_response_blocks_automatic_resubmission(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ, {"OPENROUTER_API_KEY": "test-only"}):
            with patch.object(scout, "urlopen", side_effect=TimeoutError("lost response")) as request:
                with self.assertRaises(TimeoutError):
                    scout.Model(Path(directory), "test/model").ask("select", {}, scout.PLAN)
                with self.assertRaisesRegex(RuntimeError, "uncertain outcome"):
                    scout.Model(Path(directory), "test/model").ask("select", {}, scout.PLAN)
                self.assertEqual(1, request.call_count)

    def test_fabricated_citation_prevents_catalog_publication(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source.py"
            content = "def explicit_contract_with_long_unique_name(): pass\n"
            source.write_text(content)
            collect.write_json(root / "public-evidence.json", [{"repo": "test/repo", "commit": "a" * 40,
                "license": "MIT", "source_files": [{"path": "source.py", "local_path": str(source),
                "sha256": hashlib.sha256(content.encode()).hexdigest()}]}])
            card = {key: "test" for key in scout.CARD["required"]}
            card.update(repo="test/repo", commit="a" * 40, conditions=[], baggage=[], uncertainties=[],
                        evidence=[{"path": "source.py", "kind": "implementation", "claim": "test",
                                   "anchor": "this fabricated behavior is absent"}])
            proposals = root / "proposals.json"
            output = root / "catalog.json"
            collect.write_json(proposals, {"cards": [card]})
            with self.assertRaisesRegex(ValueError, "unambiguous match"):
                verify(root, proposals, output)
            self.assertFalse(output.exists())
            valid = dict(card, id="supported", evidence=[dict(card["evidence"][0], anchor=content.strip())])
            screened = scout.screen_anchors(root, [card, valid])
            self.assertEqual([valid], screened["cards"])
            self.assertEqual([card["id"]], [row["id"] for row in screened["rejections"]])

    def test_unchanged_revision_reuses_capture_but_rechecks_head(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(collect, "ROOT", Path(directory)):
            root = Path(directory)
            cache = root / "cache"
            cache.mkdir()
            collect.write_json(root / "selection.json", [{"repo": "test/repo"}])
            pin = {"repo": "test/repo", "id": 1, "commit": "a" * 40, "license": "MIT",
                   "license_notice": "Permission is hereby granted", "license_path": "LICENSE",
                   "description": "test", "paths": ["README.md", "source.py"], "tree_truncated": False,
                   "readme_path": "README.md", "readme": "Test implementation"}
            collect.write_json(cache / "test_repo.pin.json", pin)
            metadata = {"full_name": "test/repo", "default_branch": "main", "license": {"spdx_id": "MIT"}}
            with patch.object(collect, "fetch", side_effect=[json.dumps(metadata).encode(), json.dumps({"sha": "a" * 40}).encode()]) as fetch:
                collect.prepare(cache)
                self.assertEqual(2, fetch.call_count)
                self.assertTrue(all("max_age" in call.kwargs for call in fetch.call_args_list))
                self.assertFalse(any("trees" in call.args[0] for call in fetch.call_args_list))

    def test_pin_replay_is_network_free(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(collect, "ROOT", Path(directory)):
            root = Path(directory)
            collect.write_json(root / "selection.json", [{"repo": "test/repo"}])
            collect.write_json(root / "test_repo.pin.json", {"repo": "test/repo", "commit": "a" * 40,
                "license": "MIT", "description": "test", "paths": ["README.md"],
                "readme_path": "README.md", "readme": "README content", "tree_truncated": False})
            collect.write_json(root / "pins.json", {"sources": [{"repo": "test/repo", "commit": "a" * 40}]})
            with patch.object(collect, "fetch", side_effect=AssertionError("Unexpected network request")):
                collect.prepare(root, root / "pins.json")

    def test_output_html_escapes_upstream_text(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "public-evidence.json", [])
            collect.write_json(root / "catalog.json", {"cards": [{"title": "<script>alert(1)</script>",
                "repo": "test/repo", "mechanism": "<img src=x onerror=alert(1)>", "benefit": "test",
                "conditions": [], "baggage": [], "uncertainties": [], "evidence": []}]})
            scout.publish(root, root)
            content = (root / "index.html").read_text()
            self.assertNotIn("<script>", content)
            self.assertIn("&lt;script&gt;", content)


if __name__ == "__main__":
    unittest.main()
