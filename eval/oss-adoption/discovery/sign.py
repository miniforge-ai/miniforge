"""Verify GitHub-signed commits on a temporary branch before target publication.

Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import subprocess
from collections.abc import Iterator
from contextlib import contextmanager
from typing import Any
from uuid import uuid4

REPOSITORY = "miniforge-ai/miniforge"
STATE = "oss-catalog-state"
BATCH_BYTES = 7_000_000
BATCH_FILES = 80
Change = tuple[str, str, str]
MUTATION = """
mutation($input: CreateCommitOnBranchInput!) {
  createCommitOnBranch(input: $input) { commit { oid } }
}
"""
SIGNATURE = """
query($oid: GitObjectID!) {
  repository(owner: "miniforge-ai", name: "miniforge") {
    object(oid: $oid) { ... on Commit { signature { wasSignedByGitHub } } }
  }
}
"""


# Layer 0
def git(*args: str) -> bytes:
    return subprocess.run(["git", *args], stdout=subprocess.PIPE, check=True).stdout


def oid(raw: object) -> str:
    if not isinstance(raw, str) or not re.fullmatch("[a-f0-9]{40}", raw):
        raise ValueError("Invalid Git object ID")
    return raw


def api(resource: str, *, delete: bool = False, **body: object) -> dict[str, Any]:
    endpoint = "graphql" if resource == "graphql" else f"repos/{REPOSITORY}/{resource}"
    args = ["gh", "api", "--hostname", "github.com", endpoint]
    if delete:
        args.extend(["--method", "DELETE"])
    payload = None
    if body:
        args.extend(["--input", "-"])
        payload = json.dumps(body, ensure_ascii=False).encode()
    response = subprocess.run(args, input=payload, stdout=subprocess.PIPE, check=True)
    result: dict[str, Any] = json.loads(response.stdout) if response.stdout else {}
    return result


# Layer 1
def value(*args: str) -> str:
    return git(*args).decode().strip()


def changes(parent: str, tree: str, state: bool) -> list[Change]:
    raw = git("diff-tree", "-r", "--no-renames", "--no-abbrev", "--no-commit-id", "--raw", "-z", parent, tree)
    fields = raw.decode().split("\0")
    changed = []
    for header, path in zip(fields[:-1:2], fields[1::2], strict=True):
        old, mode, _, sha, status = header[1:].split()
        if state and not (path.startswith(("cache/", "history/", "site/"))
                          or path == "products/miniforge/implementations.json"):
            raise ValueError("Unexpected catalog path")
        if {old, mode} - {"000000", "100644"} or status not in {"A", "M", "D"}:
            raise ValueError("Signing requires regular non-executable files")
        changed.append((path, old if status == "D" else mode, oid(sha)))
    if not changed:
        raise ValueError("Empty catalog change")
    return changed


def batches(diff: list[Change], state: bool) -> Iterator[list[Change]]:
    """Only group state files. Send a large blob alone and keep the reviewed candidate atomic."""
    if not state:
        yield diff
        return
    batch: list[Change] = []
    size = 0
    for item in diff:
        length = 0 if item[2] == "0" * 40 else int(git("cat-file", "-s", item[2]))
        if batch and (size + length > BATCH_BYTES or len(batch) >= BATCH_FILES):
            yield batch
            batch, size = [], 0
        batch.append(item)
        size += length
    yield batch


@contextmanager
def staging(parent: str) -> Iterator[str]:
    branch = f"mf/catalog-signing-{uuid4()}"
    api("git/refs", ref="refs/heads/" + branch, sha=parent)
    try:
        yield branch
    finally:
        api("git/refs/heads/" + branch, delete=True)


def create(branch: str, parent: str, message: str, batch: list[Change]) -> str:
    files: dict[str, list[dict[str, str]]] = {"additions": [], "deletions": []}
    for path, _, sha in batch:
        if sha == "0" * 40:
            files["deletions"].append({"path": path})
        else:
            content = base64.b64encode(git("cat-file", "blob", sha)).decode()
            files["additions"].append({"path": path, "contents": content})
    title, _, body = message.partition("\n")
    data = {"branch": {"repositoryNameWithOwner": REPOSITORY, "branchName": branch},
            "expectedHeadOid": parent, "message": {"headline": title, "body": body.strip()}, "fileChanges": files}
    result = api("graphql", query=MUTATION, variables={"input": data})
    return oid(result["data"]["createCommitOnBranch"]["commit"]["oid"])


def verified_tree(parent: str, sha: str) -> str:
    commit = api("commits/" + sha + "?per_page=1")
    verification = commit["commit"]["verification"]
    if verification["verified"] is not True or verification["reason"] != "valid":
        raise ValueError("GitHub did not verify the catalog signature")
    author = commit.get("author") or {}
    expected = os.environ["OSS_CATALOG_APP_SLUG"] + "[bot]"
    if author.get("type") != "Bot" or author.get("login") != expected:
        raise ValueError("Unexpected catalog App author")
    # createCommitOnBranch uses the web committer and the token owner's author.
    if (commit.get("committer") or {}).get("login") != "web-flow":
        raise ValueError("Unexpected catalog committer")
    # A valid personal signature can also carry the bot's author metadata.
    result = api("graphql", query=SIGNATURE, variables={"oid": sha})
    if result["data"]["repository"]["object"]["signature"]["wasSignedByGitHub"] is not True:
        raise ValueError("Catalog signature was not made by GitHub")
    if commit["sha"] != sha or [p["sha"] for p in commit["parents"]] != [parent]:
        raise ValueError("Unexpected signed catalog commit")
    tree = oid(commit["commit"]["tree"]["sha"])
    git("fetch", "--no-tags", "origin", sha)
    if git("show", "-s", "--format=%H %T %P", "FETCH_HEAD").decode().strip() != f"{sha} {tree} {parent}":
        raise ValueError("Fetched commit differs from verified commit")
    return tree


def published_head() -> str | None:
    branch = git("branch", "--show-current").decode().strip()
    if not branch or branch in {STATE, "main"}:
        raise ValueError("Expected an implementation branch")
    ref = "refs/heads/" + branch
    remote = git("ls-remote", "--refs", "origin", ref).decode().strip()
    if not remote:
        return None
    sha, name = remote.split("\t")
    if name != ref:
        raise ValueError("Unexpected remote branch")
    return oid(sha)


# Layer 2
def sign_changes(parent: str, tree: str, message: str, state: bool, checkpoint: str | None) -> str:
    diff = changes(parent, tree, state)
    if not state and (existing := published_head()):
        if existing != checkpoint:
            raise ValueError("Remote head was not checkpointed by this attempt")
        if verified_tree(parent, existing) != tree:
            raise ValueError("Published head differs from reviewed tree")
        return existing
    with staging(parent) as branch:
        for batch in batches(diff, state):
            sha = create(branch, parent, message, batch)
            remote = verified_tree(parent, sha)
            if changes(parent, remote, state) != batch:
                raise ValueError("Signed changes differ from intended files")
            parent = sha
    if remote != tree:
        raise ValueError("Remote tree differs from local tree")
    return sha


# Command interface
def prepare(message: str | None, candidate: tuple[str, str] | None, checkpoint: str | None = None) -> str:
    if (os.environ.get("GITHUB_REPOSITORY") != REPOSITORY or not os.environ.get("GH_TOKEN")
            or not os.environ.get("OSS_CATALOG_APP_SLUG")):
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
    sha = sign_changes(parent, tree, message, candidate is None, checkpoint)
    git("update-ref", "HEAD", sha, head)
    return sha


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--message")
    mode.add_argument("--candidate", nargs=2, metavar=("BASELINE", "REVIEWED"))
    parser.add_argument("--checkpoint")
    args = parser.parse_args()
    print(prepare(args.message, tuple(args.candidate) if args.candidate else None, args.checkpoint))
