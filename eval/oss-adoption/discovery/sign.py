"""Prepare a verified GitHub App commit without publishing any remote ref.

Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import subprocess
from collections.abc import Iterable
from typing import Any

REPOSITORY = "miniforge-ai/miniforge"
STATE = "oss-catalog-state"
BATCH_BYTES = 3_000_000


# Layer 0
def git(*args: str) -> bytes:
    return subprocess.run(["git", *args], stdout=subprocess.PIPE, check=True).stdout


def oid(raw: object) -> str:
    if not isinstance(raw, str) or not re.fullmatch("[a-f0-9]{40}", raw):
        raise ValueError("Invalid Git object ID")
    return raw


def api(resource: str, **body: object) -> dict[str, Any]:
    args = ["gh", "api", "--hostname", "github.com", f"repos/{REPOSITORY}/git/{resource}"]
    payload = None
    if body:
        args.extend(["--input", "-"])
        payload = json.dumps(body, ensure_ascii=False).encode()
    response = subprocess.run(args, input=payload, stdout=subprocess.PIPE, check=True)
    result: dict[str, Any] = json.loads(response.stdout)
    return result


# Layer 1
def value(*args: str) -> str:
    return git(*args).decode().strip()


def changes(parent: str, tree: str, state: bool) -> list[tuple[str, str, str]]:
    raw = git("diff-tree", "-r", "--no-renames", "--no-abbrev", "--no-commit-id", "--raw", "-z", parent, tree)
    fields = raw.decode().split("\0")
    changed = []
    for header, path in zip(fields[:-1:2], fields[1::2], strict=True):
        old, mode, _, sha, status = header[1:].split()
        if state and not (path.startswith(("cache/", "history/", "site/"))
                          or path == "products/miniforge/implementations.json"):
            raise ValueError("Unexpected catalog path")
        if {old, mode} - {"000000", "100644", "100755"} or status not in {"A", "M", "D"}:
            raise ValueError("Only regular file changes can be signed")
        changed.append((path, old if status == "D" else mode, oid(sha)))
    if not changed:
        raise ValueError("Empty catalog change")
    return changed


def entry(path: str, mode: str, sha: str) -> dict[str, str | None]:
    item: dict[str, str | None] = {"path": path, "mode": mode, "type": "blob"}
    if sha == "0" * 40:
        return dict(item, sha=None)
    data = git("cat-file", "blob", sha)
    try:
        text = data.decode()
        if len(json.dumps(text, ensure_ascii=False).encode()) < BATCH_BYTES:
            return dict(item, content=text)
    except UnicodeDecodeError:
        pass
    blob = api("blobs", content=base64.b64encode(data).decode(), encoding="base64")
    if blob["sha"] != sha:
        raise ValueError("Uploaded catalog blob changed")
    return dict(item, sha=sha)


def upload(base: str, tree: str, items: Iterable[dict[str, str | None]]) -> None:
    batch: list[dict[str, str | None]] = []
    size = 0
    for item in items:
        length = len(json.dumps(item, ensure_ascii=False).encode())
        if batch and size + length > BATCH_BYTES:
            base = oid(api("trees", base_tree=base, tree=batch)["sha"])
            batch, size = [], 0
        batch.append(item)
        size += length
    if api("trees", base_tree=base, tree=batch)["sha"] != tree:
        raise ValueError("Remote tree differs from local tree")


def signed_commit(parent: str, tree: str, message: str) -> str:
    # GitHub supplies both identities and the signature for an authenticated App.
    sha = oid(api("commits", tree=tree, parents=[parent], message=message)["sha"])
    commit = api("commits/" + sha)
    verification = commit["verification"]
    if verification["verified"] is not True or verification["reason"] != "valid":
        raise ValueError("GitHub did not verify the catalog signature")
    if (commit["sha"] != sha or commit["tree"]["sha"] != tree
            or [p["sha"] for p in commit["parents"]] != [parent]):
        raise ValueError("Unexpected signed catalog commit")
    return sha


# Layer 2
def prepare(message: str | None, candidate: tuple[str, str] | None) -> str:
    if os.environ.get("GITHUB_REPOSITORY") != REPOSITORY or not os.environ.get("GH_TOKEN"):
        raise ValueError("Catalog signing requires a hosted App token")
    head = oid(value("rev-parse", "HEAD"))
    if candidate:
        parent, reviewed = map(oid, candidate)
        if head != reviewed or value("rev-list", "--parents", "-1", head) != f"{head} {parent}":
            raise ValueError("Reviewed commit or baseline changed")
        tree = oid(value("rev-parse", head + "^{tree}"))
        message = value("log", "-1", "--format=%B", head)
    else:
        if value("branch", "--show-current") != STATE:
            raise ValueError("Wrong catalog state branch")
        parent, tree = head, oid(value("write-tree"))
    if not message:
        raise ValueError("Empty catalog commit message")
    diff = changes(parent, tree, candidate is None)
    upload(value("rev-parse", parent + "^{tree}"), tree, (entry(*change) for change in diff))
    sha = signed_commit(parent, tree, message)
    git("fetch", "--no-tags", "origin", sha)
    if value("show", "-s", "--format=%H %T %P", "FETCH_HEAD") != f"{sha} {tree} {parent}":
        raise ValueError("Fetched commit differs from verified commit")
    git("update-ref", "HEAD", sha, head)
    return sha


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--message")
    mode.add_argument("--candidate", nargs=2, metavar=("BASELINE", "REVIEWED"))
    args = parser.parse_args()
    print(prepare(args.message, tuple(args.candidate) if args.candidate else None))
