"""Offline publication contracts. No token or network access is required.

Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""
from __future__ import annotations

import os
import unittest
from unittest.mock import call
from unittest.mock import patch

import sign

BASE, HEAD, TREE, SIGNED = (c * 40 for c in "abcd")
TOKEN = {"GH_TOKEN": "fixture", "GITHUB_REPOSITORY": sign.REPOSITORY}


class SigningTests(unittest.TestCase):
    def test_app_supplies_identities_and_signature(self) -> None:
        valid = {"sha": SIGNED, "verification": {"verified": True, "reason": "valid"},
                 "tree": {"sha": TREE}, "parents": [{"sha": BASE}]}
        with patch.object(sign, "api", side_effect=[{"sha": SIGNED}, valid]) as api:
            self.assertEqual(SIGNED, sign.signed_commit(BASE, TREE, "message"))
            self.assertEqual([call("commits", tree=TREE, parents=[BASE], message="message"),
                              call("commits/" + SIGNED)], api.call_args_list)
        mismatches: list[dict[str, object]] = [
            {"sha": HEAD}, {"tree": {"sha": HEAD}}, {"parents": []},
            {"parents": [{"sha": BASE}, {"sha": HEAD}]},
            {"verification": {"verified": False, "reason": "unsigned"}},
            {"verification": {"verified": True, "reason": "unknown"}}]
        for mismatch in mismatches:
            with self.subTest(mismatch=mismatch), self.assertRaises(ValueError), \
                    patch.object(sign, "api", side_effect=[{"sha": SIGNED}, {**valid, **mismatch}]):
                sign.signed_commit(BASE, TREE, "message")

    def test_staged_state_uses_the_index_and_checks_the_fetched_object(self) -> None:
        expected = f"{SIGNED} {TREE} {BASE}"
        for result in [expected, f"{HEAD} {TREE} {BASE}"]:
            with patch.dict(os.environ, TOKEN), patch.object(sign, "git") as git, \
                    patch.object(sign, "changes", return_value=[]), patch.object(sign, "upload"), \
                    patch.object(sign, "signed_commit", return_value=SIGNED), \
                    patch.object(sign, "value", side_effect=[BASE, sign.STATE, TREE, HEAD, result]) as value:
                if result == expected:
                    self.assertEqual(SIGNED, sign.prepare("state", None))
                    git.assert_called_with("update-ref", "HEAD", SIGNED, BASE)
                else:
                    with self.assertRaises(ValueError):
                        sign.prepare("state", None)
                    git.assert_called_once_with("fetch", "--no-tags", "origin", SIGNED)
                self.assertIn(call("write-tree"), value.call_args_list)

    def test_candidate_uses_reviewed_tree_and_replaces_only_the_worker_head(self) -> None:
        values = [HEAD, f"{HEAD} {BASE}", TREE, "candidate", BASE, f"{SIGNED} {TREE} {BASE}"]
        with patch.dict(os.environ, TOKEN), patch.object(sign, "git") as git, \
                patch.object(sign, "changes", return_value=[]) as changes, patch.object(sign, "upload"), \
                patch.object(sign, "signed_commit", return_value=SIGNED) as signed, \
                patch.object(sign, "value", side_effect=values) as value:
            self.assertEqual(SIGNED, sign.prepare(None, (BASE, HEAD)))
            self.assertIn(call("rev-parse", HEAD + "^{tree}"), value.call_args_list)
            changes.assert_called_once_with(BASE, TREE, False)
            signed.assert_called_once_with(BASE, TREE, "candidate")
            git.assert_called_with("update-ref", "HEAD", SIGNED, HEAD)

    def test_wrong_branch_moved_head_extra_parent_and_missing_token_fail_before_upload(self) -> None:
        with patch.dict(os.environ, TOKEN), patch.object(sign, "api") as api:
            for values, candidate in [([BASE, "main"], None), ([BASE], (BASE, HEAD)),
                                      ([HEAD, f"{HEAD} {BASE} {SIGNED}"], (BASE, HEAD))]:
                with self.assertRaises(ValueError), patch.object(sign, "value", side_effect=values):
                    sign.prepare("invalid", candidate)
            with self.assertRaises(ValueError), patch.dict(os.environ, {"GH_TOKEN": ""}):
                sign.prepare("invalid", None)
            api.assert_not_called()

    def test_raw_diff_preserves_paths_modes_and_deletions(self) -> None:
        zero = "0" * 40
        raw = (f":000000 100755 {zero} {HEAD} A\0site/a b\0"
               f":100644 000000 {HEAD} {zero} D\0cache/old\0")
        with patch.object(sign, "git", return_value=raw.encode()):
            self.assertEqual([("site/a b", "100755", HEAD), ("cache/old", "100644", zero)],
                             sign.changes(BASE, TREE, True))
        self.assertIsNone(sign.entry("cache/old", "100644", zero)["sha"])
        for invalid in [raw.replace("site/", "other/"), raw.replace("100755", "120000"), ""]:
            with self.assertRaises(ValueError), patch.object(sign, "git", return_value=invalid.encode()):
                sign.changes(BASE, TREE, True)

    def test_large_and_binary_blobs_and_intermediate_trees_are_bound(self) -> None:
        with patch.object(sign, "BATCH_BYTES", 8), patch.object(sign, "api", return_value={"sha": HEAD}) as api:
            for data in [b"abcdefgh", b"\xff"]:
                with patch.object(sign, "git", return_value=data):
                    self.assertEqual(HEAD, sign.entry("cache/a", "100644", HEAD)["sha"])
                    with self.assertRaises(ValueError):
                        sign.entry("cache/a", "100644", TREE)
            with patch.object(sign, "git", return_value=b"hello"):
                self.assertEqual("hello", sign.entry("site/a", "100644", HEAD)["content"])
            api.reset_mock()
            with self.assertRaises(ValueError):
                sign.upload(BASE, TREE, [{"path": "a"}, {"path": "b"}])
            self.assertEqual([call("trees", base_tree=BASE, tree=[{"path": "a"}]),
                              call("trees", base_tree=HEAD, tree=[{"path": "b"}])], api.call_args_list)
