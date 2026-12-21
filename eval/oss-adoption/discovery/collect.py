"""Prepare bounded, pinned OSS evidence for a discovery agent.

Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""
from __future__ import annotations

import argparse
import base64
import fcntl
import hashlib
import json
import os
import re
import subprocess
import tempfile
import time
from email.utils import parsedate_to_datetime
from pathlib import Path
from urllib.parse import quote

ROOT = Path(__file__).resolve().parent
LIMIT = 2_000_000
TREE_BYTES = 8_000_000
BATCH_BYTES = 32_000_000
BATCH_REQUESTS = 100
BUDGET_EXHAUSTED = "Source request or byte budget exhausted"
SOURCE_DEFERRAL_SECONDS = 24 * 60 * 60
CURL_RECEIVE_ERROR = 56
CURL_FILESIZE_EXCEEDED = 63
PINNED_TREE = re.compile(r"https://api\.github\.com/repos/[^/]+/[^/]+/git/trees/[0-9a-f]{40}\?recursive=1")
PINNED_ARCHIVE = re.compile(r"https://codeload\.github\.com/[^/]+/[^/]+/tar\.gz/[0-9a-f]{40}")


class SourceUnavailable(RuntimeError):
    pass


def require_sha(commit: str) -> str:
    if not isinstance(commit, str) or not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise ValueError("Source revisions must be full lowercase 40-character commit SHAs")
    return commit


def write_json(path: Path, value: object) -> None:
    pending = path.with_suffix(path.suffix + ".pending")
    pending.write_text(json.dumps(value, indent=2) + "\n")
    pending.replace(path)


def _size_refusal(result: subprocess.CompletedProcess[str], received: int, limit: int) -> bool:
    if result.returncode != CURL_RECEIVE_ERROR:
        return result.returncode == CURL_FILESIZE_EXCEEDED
    # curl 8.7.1 reports both header and mid-stream size refusals as receive errors.
    return ((received == 0 and "Maximum file size exceeded" in result.stderr)
            or (received == limit and "Exceeded the maximum allowed file size" in result.stderr))


def fetch(url: str, cache: Path, limit: int = LIMIT, max_age: int | None = None, *,
          retain: bool = True) -> bytes:
    if retain:
        return _fetch(url, cache, limit, max_age, cache)
    # Keep partial archives out of the durable cache even when a download fails.
    with tempfile.TemporaryDirectory() as scratch:
        return _fetch(url, cache, limit, max_age, Path(scratch))


def _fetch(url: str, cache: Path, limit: int, max_age: int | None, payloads: Path) -> bytes:
    key = hashlib.sha256(url.encode()).hexdigest()
    saved = payloads / key
    if saved.is_file() and max_age is None:
        return saved.read_bytes()
    log_path = cache / "requests.jsonl"
    requests = [json.loads(line) for line in log_path.read_text().splitlines()] if log_path.exists() else []
    checked_at = max((row.get("at", 0) for row in requests
                      if row.get("url") == url and row.get("status", 200) == 200), default=0)
    # Filesystem mtimes are reset by Git checkout; the visit ledger survives transport.
    if saved.is_file() and max_age is not None and time.time() - checked_at < max_age:
        return saved.read_bytes()
    unavailable_path = cache / "unavailable.json"
    unavailable = json.loads(unavailable_path.read_text()) if unavailable_path.exists() else {}
    if time.time() < unavailable.get(key, {}).get("until", 0):
        raise SourceUnavailable(f"Source is temporarily deferred: {url}")
    pause = cache / "deferred-until.json"
    if pause.is_file() and time.time() < json.loads(pause.read_text())["until"]:
        raise RuntimeError("Source host is paused after a failed request; see deferred-until.json")
    run = os.environ.setdefault("OSS_DISCOVERY_RUN", os.urandom(8).hex())
    current = [row for row in requests if row.get("run") == run]
    remaining = BATCH_BYTES - sum(row["bytes"] for row in current)
    if len(current) >= BATCH_REQUESTS or remaining <= 0 or limit <= 0:
        raise RuntimeError(BUDGET_EXHAUSTED)
    constrained = limit > remaining
    if constrained:
        # Only the disposable product archive may use a smaller transfer window.
        if payloads == cache or not PINNED_ARCHIVE.fullmatch(url):
            raise RuntimeError(BUDGET_EXHAUSTED)
        limit = remaining
    pending = saved.with_suffix(".pending")
    headers = saved.with_suffix(".headers")
    # A refusal based on Content-Length can leave an earlier partial file untouched.
    pending.unlink(missing_ok=True)
    headers.unlink(missing_ok=True)
    token = os.environ.get("GH_TOKEN") if url.startswith("https://api.github.com/") else None
    configuration = f'header = "Authorization: Bearer {token}"\n' if token else ""
    result = subprocess.run(
        ["curl", "--fail", "--silent", "--show-error", "--max-time", "30",
         "--max-filesize", str(limit), "--dump-header", str(headers),
         "--output", str(pending), "--user-agent", "Miniforge-OSS-discovery-pilot",
         "--config", "-", url],
        input=configuration, capture_output=True, text=True, check=False,
    )
    time.sleep(1)
    received = pending.stat().st_size if pending.is_file() else 0
    overrun = constrained and not result.returncode and received > limit
    if result.returncode or overrun:
        statuses = [int(line.split()[1]) for line in headers.read_text().splitlines()
                    if line.startswith("HTTP/")] if headers.is_file() else []
        status = statuses[-1] if statuses else None
        size_refused = status == 200 and _size_refusal(result, received, limit)
        if overrun or (constrained and size_refused):
            with log_path.open("a") as log:
                log.write(json.dumps({"url": url, "bytes": received, "run": run, "at": time.time(),
                                      "status": "budget"}) + "\n")
            raise RuntimeError(BUDGET_EXHAUSTED)
        oversized_tree = size_refused and PINNED_TREE.fullmatch(url) is not None
        if status in (404, 410) or oversized_tree:
            pending.unlink(missing_ok=True)
            unavailable[key] = {"url": url, "until": time.time() + SOURCE_DEFERRAL_SECONDS}
            write_json(unavailable_path, unavailable)
            with log_path.open("a") as log:
                log.write(json.dumps({"url": url, "bytes": received, "run": run, "at": time.time(),
                                      "status": "oversized" if oversized_tree else status}) + "\n")
            raise SourceUnavailable(f"Source is unavailable: {url}")
        until = time.time() + 86400
        if headers.is_file():
            for line in headers.read_text().splitlines():
                name, _, value = line.partition(":")
                try:
                    if name.lower() == "retry-after":
                        value = value.strip()
                        retry_at = time.time() + int(value) if value.isdigit() else parsedate_to_datetime(value).timestamp()
                        until = max(until, retry_at)
                    elif name.lower() == "x-ratelimit-reset":
                        until = max(until, float(value))
                except (ValueError, TypeError, OverflowError):
                    pass
        write_json(pause, {"until": until, "url": url, "reason": "source request failed"})
        raise RuntimeError(f"Source request failed. Pause before retrying. {url}: {result.stderr}")
    pending.replace(saved)
    with (cache / "requests.jsonl").open("a") as log:
        log.write(json.dumps({"url": url, "bytes": saved.stat().st_size, "run": run, "at": time.time()}) + "\n")
    return saved.read_bytes()


def raw(repo: str, commit: str, path: str, cache: Path) -> str:
    url = f"https://raw.githubusercontent.com/{repo}/{commit}/{quote(path, safe='/')}"
    return fetch(url, cache).decode("utf-8")


def path_sample(paths: list[str], *, suffixes: tuple[str, ...] | None = None) -> list[str]:
    allowed = suffixes if suffixes is not None else (".md", ".py", ".rs", ".clj", ".go", ".ts", ".tsx")
    eligible = [path for path in paths if path.endswith(allowed)
                and not any(part in path.split("/") for part in ("vendor", "node_modules", "generated", ".git", "dist"))]
    groups: dict[str, list[str]] = {}
    for path in eligible:
        group = "/".join(path.split("/")[:2])
        groups.setdefault(group, []).append(path)
    sample = []
    for index in range(200):
        for group in sorted(groups):
            if index < len(groups[group]):
                sample.append(groups[group][index])
            if len(sample) == 600:
                return sample
    return sample


def prepare(cache: Path, pins_path: Path | None = None, selection: Path | None = None) -> None:
    candidates = json.loads((selection or ROOT / "selection.json").read_text())
    if len(candidates) > 8 or len({row["repo"].lower() for row in candidates}) != len(candidates):
        raise ValueError("One acquisition batch admits at most eight distinct repositories")
    pins = {row["repo"]: row for row in json.loads(pins_path.read_text())["sources"]} if pins_path else {}
    for snapshot in pins.values():
        require_sha(snapshot["commit"])
    inputs = []
    for candidate in candidates:
        repo = candidate["repo"]
        pin = cache / (repo.replace("/", "_") + ".pin.json")
        entry = None
        if pin.is_file():
            entry = json.loads(pin.read_text())
            require_sha(entry["commit"])
            if repo in pins and entry["commit"] != pins[repo]["commit"]:
                raise ValueError(f"Use a fresh cache for the requested revision: {repo}")
        if repo not in pins or entry is None:
            try:
                metadata = json.loads(fetch(f"https://api.github.com/repos/{repo}", cache, max_age=86400))
            except SourceUnavailable:
                print("deferred", repo, "repository unavailable", flush=True)
                continue
            if metadata.get("private") or metadata.get("fork") or metadata.get("archived"):
                print("deferred", repo, "private, fork, or archived", flush=True)
                continue
            if (metadata.get("license") or {}).get("spdx_id") not in ("MIT", "Apache-2.0"):
                print("deferred", repo, "license requires review", flush=True)
                continue
            if metadata["full_name"].lower() != repo.lower():
                raise ValueError(f"Repository moved; review admission before following it: {repo}")
            head = quote(metadata["default_branch"], safe="")
            commit = require_sha(pins[repo]["commit"] if repo in pins else json.loads(
                fetch(f"https://api.github.com/repos/{repo}/commits/{head}", cache, max_age=86400))["sha"])
            if entry is not None and entry["commit"] != commit:
                entry = None
            if entry is not None and not entry.get("license_detection_url"):
                entry = None
        if entry is None:
            tree_url = f"https://api.github.com/repos/{repo}/git/trees/{commit}?recursive=1"
            try:
                tree = json.loads(fetch(tree_url, cache, TREE_BYTES))
            except SourceUnavailable:
                print("deferred", repo, "pinned tree unavailable or oversized", flush=True)
                continue
            paths = [node["path"] for node in tree["tree"] if node["type"] == "blob"]
            readme = next((p for p in paths if p.lower() in ("readme.md", "readme.rst", "readme.txt", "readme")), None)
            license_path = next((p for p in paths if p.lower() in ("license", "license.md", "license.txt")), None)
            if not readme or not license_path:
                print("deferred", repo, "no root README or license notice", flush=True)
                continue
            license_url = f"https://api.github.com/repos/{repo}/license?ref={commit}"
            try:
                snapshot_license = json.loads(fetch(license_url, cache))
            except SourceUnavailable:
                print("deferred", repo, "pinned license unavailable", flush=True)
                continue
            notice = base64.b64decode(snapshot_license["content"]).decode("utf-8")
            spdx = (snapshot_license.get("license") or {}).get("spdx_id")
            if snapshot_license["path"] != license_path:
                print("deferred", repo, "license path requires review", flush=True)
                continue
            if spdx not in ("MIT", "Apache-2.0"):
                print("deferred", repo, "pinned license requires review", flush=True)
                continue
            expected = "Permission is hereby granted" if spdx == "MIT" else "Apache License"
            if expected not in notice:
                print("deferred", repo, "license notice needs review", flush=True)
                continue
            entry = {"repo": repo, "id": metadata["id"], "commit": commit, "license": spdx,
                     "license_path": license_path, "license_notice": notice,
                     "license_detection_url": license_url,
                     "description": metadata["description"], "paths": paths,
                     "tree_truncated": tree.get("truncated", False), "readme_path": readme,
                     "readme": raw(repo, commit, readme, cache)}
            notice_path = next((p for p in paths if p.lower() in ("notice", "notice.md", "notice.txt")), None)
            if notice_path:
                entry["attribution_notice"] = raw(repo, commit, notice_path, cache)
            write_json(pin, entry)
        pointer = entry["readme"].strip()
        if pointer in entry["paths"] and pointer.endswith(".md"):
            entry["readme_link"] = entry["readme_path"]
            entry["readme_path"] = pointer
            entry["readme"] = raw(repo, entry["commit"], pointer, cache)
            write_json(pin, entry)
        inputs.append({"repo": entry["repo"], "commit": entry["commit"], "license": entry["license"],
                       "description": entry["description"], "readme_path": entry["readme_path"],
                       "readme": entry["readme"][:18000], "readme_truncated": len(entry["readme"]) > 18000,
                       "paths_sample": path_sample(entry["paths"]),
                       "all_path_count": len(entry["paths"]), "tree_truncated": entry["tree_truncated"]})
        print("prepared", repo, flush=True)
    write_json(cache / "public-inputs.json", inputs)


def inspect_selected(cache: Path, plan: Path) -> None:
    chosen = json.loads(plan.read_text())["repositories"]
    if len(chosen) > 8 or len({row["repo"].lower() for row in chosen}) != len(chosen):
        raise ValueError("Inspect each repository once per acquisition batch")
    inputs = json.loads((cache / "public-inputs.json").read_text())
    by_repo = {entry["repo"]: entry for entry in inputs}
    for selection in chosen:
        repo = selection["repo"]
        entry = by_repo[repo]
        pin = json.loads((cache / (repo.replace("/", "_") + ".pin.json")).read_text())
        if pin["commit"] != entry["commit"] or pin["repo"] != entry["repo"]:
            raise ValueError("Pin and prepared input revisions differ; run prepare before inspection")
        require_sha(pin["commit"])
        paths = list(dict.fromkeys(selection["files"]))
        if len(paths) > 3 or not set(paths) <= set(pin["paths"]):
            raise ValueError(f"Selection exceeds scope or references a missing file: {repo}")
        entry["source_files"] = []
        for path in paths:
            if path.startswith("/") or ".." in Path(path).parts:
                raise ValueError("Source paths must stay inside the snapshot")
            content = raw(repo, pin["commit"], path, cache)
            local = cache / "source" / repo / pin["commit"] / path
            local.parent.mkdir(parents=True, exist_ok=True)
            local.write_text(content)
            entry["source_files"].append({"path": path, "sha256": hashlib.sha256(content.encode()).hexdigest(),
                                          "content": content[:20000], "truncated": len(content) > 20000,
                                          "local_path": str(local)})
        print("inspected", repo, len(paths), flush=True)
        write_json(cache / "public-evidence.json", inputs)
    write_json(cache / "public-evidence.json", inputs)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("stage", choices=["prepare", "inspect"])
    parser.add_argument("cache", type=Path)
    parser.add_argument("--plan", type=Path)
    parser.add_argument("--pins", type=Path)
    parser.add_argument("--selection", type=Path)
    args = parser.parse_args()
    if not os.environ.get("OSS_DISCOVERY_RUN"):
        parser.error("Set OSS_DISCOVERY_RUN to one batch identifier shared by prepare and inspect")
    args.cache.mkdir(parents=True, exist_ok=True)
    with (args.cache / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if args.stage == "prepare":
            prepare(args.cache, args.pins, args.selection)
        elif args.plan:
            inspect_selected(args.cache, args.plan)
        else:
            parser.error("inspect requires --plan")
