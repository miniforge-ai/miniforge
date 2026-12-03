# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Offline collection contracts; no upstream code is executed."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import collect
import intake
from verify import verify


class CollectionTest(unittest.TestCase):
    def test_public_license_filter_and_rotation(self):
        row = {"full_name": "new/repo", "id": 9, "license": {"spdx_id": "MIT"}}
        self.assertTrue(intake.eligible(row))
        for field in ("private", "fork", "archived", "disabled"):
            self.assertFalse(intake.eligible(dict(row, **{field: True})))
        self.assertFalse(intake.eligible(dict(row, license={"spdx_id": "GPL-3.0"})))
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            collect.write_json(root / "intake.json", {"round": 1, "visits": {"old/repo": 1}})
            with patch.object(intake, "fetch", return_value=json.dumps({"items": [row]}).encode()):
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
            collect.write_json(root / "test_repo.pin.json", {"repo": "test/repo", "commit": "abc",
                "license": "MIT", "description": "test", "paths": ["README.md"],
                "readme_path": "README.md", "readme": "readme", "tree_truncated": False})
            collect.write_json(root / "pins.json", {"sources": [{"repo": "test/repo", "commit": "abc"}]})
            with patch.object(collect, "fetch", side_effect=AssertionError("Unexpected request")):
                collect.prepare(root, root / "pins.json", root / "selection.json")

    def test_fabricated_citation_blocks_publication(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source.py"
            content = "def explicit_contract_with_long_unique_name(): pass\n"
            source.write_text(content)
            collect.write_json(root / "public-evidence.json", [{"repo": "test/repo", "commit": "abc",
                "license": "MIT", "source_files": [{"path": "source.py", "local_path": str(source),
                "sha256": hashlib.sha256(content.encode()).hexdigest()}]}])
            card = {key: "test" for key in ("id", "repo", "commit", "title", "mechanism", "benefit")}
            card.update(repo="test/repo", commit="abc", conditions=[], baggage=[], uncertainties=[],
                        evidence=[{"path": "source.py", "kind": "implementation", "claim": "test",
                                   "anchor": "this fabricated behavior is absent"}])
            collect.write_json(root / "proposals.json", {"cards": [card]})
            with self.assertRaisesRegex(ValueError, "unambiguous match"):
                verify(root, root / "proposals.json", root / "catalog.json")
            self.assertFalse((root / "catalog.json").exists())
