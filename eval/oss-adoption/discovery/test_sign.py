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
TOKEN = {"GH_TOKEN": "fixture", "GITHUB_REPOSITORY": sign.REPOSITORY, "OSS_CATALOG_APP_SLUG": "catalog"}
DIFF = [("site/a", "100644", HEAD), ("cache/old", "100644", "0" * 40)]


class SigningTests(unittest.TestCase):
    def test_app_supplies_identities_and_signature(self) -> None:
        result = {"data": {"createCommitOnBranch": {"commit": {"oid": SIGNED}}}}
        with patch.object(sign, "api", return_value=result) as api, patch.object(sign, "git", return_value=b"\xff"):
            self.assertEqual(SIGNED, sign.create("temp", BASE, "title\n\nbody", DIFF))
            data = api.call_args.kwargs["variables"]["input"]
            self.assertEqual("graphql", api.call_args.args[0])
            self.assertEqual(BASE, data["expectedHeadOid"])
            self.assertEqual("temp", data["branch"]["branchName"])
            self.assertEqual({"headline": "title", "body": "body"}, data["message"])
            self.assertEqual({"additions": [{"path": "site/a", "contents": "/w=="}],
                              "deletions": [{"path": "cache/old"}]}, data["fileChanges"])

    @patch.dict(os.environ, TOKEN)
    def test_signature_parent_and_fetch_are_bound(self) -> None:
        body = {"verification": {"verified": True, "reason": "valid"}, "tree": {"sha": TREE}}
        valid = {"sha": SIGNED, "commit": body, "author": {"type": "Bot", "login": "catalog[bot]"},
                 "committer": {"login": "web-flow"}, "parents": [{"sha": BASE}]}
        proof = {"data": {"repository": {"object": {"signature": {"wasSignedByGitHub": True}}}}}
        mismatches: list[dict[str, object]] = [
            {"sha": HEAD}, {"parents": []},
            {"parents": [{"sha": BASE}, {"sha": HEAD}]},
            {"author": None}, {"author": {"type": "User", "login": "human"}},
            {"author": {"type": "Bot", "login": "other[bot]"}},
            {"committer": None}, {"committer": {"type": "User", "login": "human"}},
            {"commit": {"verification": {"verified": False, "reason": "unsigned"}}},
            {"commit": {"verification": {"verified": True, "reason": "unknown"}}}]
        for mismatch in mismatches:
            with self.subTest(mismatch=mismatch), self.assertRaises(ValueError), \
                    patch.object(sign, "api", side_effect=[{**valid, **mismatch}, proof]):
                sign.verified_tree(BASE, SIGNED)
        with patch.object(sign, "api", side_effect=[valid, proof]), patch.object(sign, "git", return_value=b"moved"):
            with self.assertRaises(ValueError):
                sign.verified_tree(BASE, SIGNED)
        with patch.object(sign, "api", side_effect=[valid, proof]), \
                patch.object(sign, "git", return_value=f"{SIGNED} {TREE} {BASE}".encode()):
            self.assertEqual(TREE, sign.verified_tree(BASE, SIGNED))
        proof["data"]["repository"]["object"]["signature"]["wasSignedByGitHub"] = False
        with patch.object(sign, "api", side_effect=[valid, proof]), self.assertRaisesRegex(ValueError, "not made"):
            sign.verified_tree(BASE, SIGNED)

    def test_state_byte_boundary_deletions_and_oversized_singleton(self) -> None:
        additions = [(f"cache/{i}", "100644", HEAD) for i in range(5)]
        diff = [*additions[:2], DIFF[1], *additions[2:]]
        with patch.object(sign, "BATCH_BYTES", 7), \
                patch.object(sign, "git", side_effect=[b"3", b"4", b"1", b"8", b"2"]) as git:
            self.assertEqual([diff[:3], diff[3:4], diff[4:5], diff[5:]], list(sign.batches(diff, True)))
            self.assertEqual([call("cat-file", "-s", HEAD)] * 5, git.call_args_list)

    def test_candidate_is_one_commit_even_above_both_state_thresholds(self) -> None:
        with patch.object(sign, "BATCH_BYTES", 1), patch.object(sign, "BATCH_FILES", 1), \
                patch.object(sign, "git", return_value=b"8") as git:
            self.assertEqual([DIFF], list(sign.batches(DIFF, False)))
            git.assert_not_called()

    def test_staged_state_uses_the_index_and_checks_each_batch(self) -> None:
        with patch.dict(os.environ, TOKEN), patch.object(sign, "git", return_value=b"1") as git, \
                patch.object(sign, "api") as api, patch.object(sign, "BATCH_FILES", 1), \
                patch.object(sign, "changes", side_effect=[DIFF, DIFF[:1], DIFF[1:]]), \
                patch.object(sign, "create", side_effect=[HEAD, SIGNED]), \
                patch.object(sign, "verified_tree", side_effect=[HEAD, TREE]) as verify, \
                patch.object(sign, "value", side_effect=[BASE, sign.STATE, TREE]) as value:
            self.assertEqual(SIGNED, sign.prepare("state", None))
            self.assertEqual([call(BASE, HEAD), call(HEAD, SIGNED)], verify.call_args_list)
            git.assert_called_with("update-ref", "HEAD", SIGNED, BASE)
            self.assertIn(call("write-tree"), value.call_args_list)
            api.assert_called_with("git/" + api.call_args_list[0].kwargs["ref"], delete=True)

    def test_candidate_uses_reviewed_tree_and_replaces_only_the_worker_head(self) -> None:
        values = [HEAD, f"{HEAD} {BASE}", TREE, "candidate"]
        with patch.dict(os.environ, TOKEN), patch.object(sign, "git", return_value=b"1") as git, \
                patch.object(sign, "changes", return_value=DIFF) as changes, patch.object(sign, "api"), \
                patch.object(sign, "verified_tree", return_value=TREE), \
                patch.object(sign, "published_head", return_value=None), \
                patch.object(sign, "create", return_value=SIGNED), \
                patch.object(sign, "value", side_effect=values) as value:
            self.assertEqual(SIGNED, sign.prepare(None, (BASE, HEAD)))
            self.assertIn(call("rev-parse", HEAD + "^{tree}"), value.call_args_list)
            changes.assert_called_with(BASE, TREE, False)
            git.assert_called_with("update-ref", "HEAD", SIGNED, HEAD)

    def test_replay_reuses_only_an_identical_verified_head(self) -> None:
        remote = [b"mf/fixture\n", f"{SIGNED}\trefs/heads/mf/fixture\n".encode()]
        with patch.object(sign, "git", side_effect=remote * 5), patch.object(sign, "changes", return_value=DIFF), \
                patch.object(sign, "verified_tree", side_effect=[TREE, HEAD, ValueError("unsigned")]) as verify, \
                patch.object(sign, "api") as api:
            for checkpoint in [None, HEAD]:
                with self.assertRaisesRegex(ValueError, "not checkpointed"):
                    sign.sign_changes(BASE, TREE, "message", False, checkpoint)
            self.assertEqual(SIGNED, sign.sign_changes(BASE, TREE, "message", False, SIGNED))
            for error in ["Published head differs", "unsigned"]:
                with self.assertRaisesRegex(ValueError, error):
                    sign.sign_changes(BASE, TREE, "message", False, SIGNED)
            self.assertEqual([call(BASE, SIGNED)] * 3, verify.call_args_list)
            api.assert_not_called()

    def test_mismatch_cleans_up_staging_without_moving_the_target(self) -> None:
        with patch.object(sign, "git", return_value=b"1") as git, patch.object(sign, "api") as api, \
                patch.object(sign, "changes", side_effect=[DIFF, DIFF[:1], DIFF, DIFF]), \
                patch.object(sign, "verified_tree", return_value=HEAD), \
                patch.object(sign, "create", return_value=SIGNED):
            for error in ["Signed changes differ", "Remote tree differs"]:
                with self.assertRaisesRegex(ValueError, error):
                    sign.sign_changes(BASE, TREE, "message", True, None)
                api.assert_called_with("git/" + api.call_args_list[-2].kwargs["ref"], delete=True)
            self.assertNotIn("update-ref", [c.args[0] for c in git.call_args_list])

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
        raw = (f":000000 100644 {zero} {HEAD} A\0site/a\0"
               f":100644 000000 {HEAD} {zero} D\0cache/old\0")
        with patch.object(sign, "git", return_value=raw.encode()):
            self.assertEqual(DIFF, sign.changes(BASE, TREE, True))
        for invalid in [raw.replace("site/", "other/"), raw.replace("100644", "120000"), ""]:
            with self.assertRaises(ValueError), patch.object(sign, "git", return_value=invalid.encode()):
                sign.changes(BASE, TREE, True)
