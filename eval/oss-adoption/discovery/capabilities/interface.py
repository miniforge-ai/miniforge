# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Read a pinned public archive as data and rank Clojure implementation evidence."""
from __future__ import annotations

import gzip
import io
import math
import re
import tarfile
from collections import Counter
from collections.abc import Mapping

ARCHIVE_BYTES = 18_000_000
EXPANDED_BYTES = 96_000_000
SOURCE_BYTES = 512_000
MATCHES = 3
SYMBOLS_PER_MATCH = 4
TITLE_WEIGHT = 3
PHRASE_WEIGHT = 5
VOCABULARY_SMOOTHING = 10
SYMBOLS = re.compile(r"\((?:defn-?|defmacro|defmulti|defmethod|defprotocol|defrecord|def)\s+(?:\^\{[^}]*\}\s+|\^\S+\s+)*([\w?!*.-]+)")
REFERENCES = re.compile(r"\bai\.miniforge\.[\w.-]+")
KEYWORDS = re.compile(r"(?<!:):([a-z][\w-]+(?:/[\w-]+)?)")
WORDS = re.compile(r"[a-z]{3,}")
STOP = frozenset("the and with for using from into that this without when only are can each".split())


# Layer 0
def snapshot(data: bytes, commit: str) -> dict[str, str]:
    """Read ordinary source files without extracting paths or following links."""
    prefix = f"miniforge-{commit}/"
    with gzip.GzipFile(fileobj=io.BytesIO(data)) as compressed:
        plain = compressed.read(EXPANDED_BYTES + 1)
    if len(plain) > EXPANDED_BYTES:
        raise ValueError("Public snapshot exceeds expanded byte limit")
    files = {}
    with tarfile.open(fileobj=io.BytesIO(plain), mode="r:") as archive:
        for entry in archive:
            if not entry.isfile():
                continue
            path = entry.name.removeprefix(prefix)
            if path == entry.name or ".." in path.split("/") or path.startswith("/"):
                raise ValueError("Unexpected public snapshot root")
            if entry.size > SOURCE_BYTES or not (path.endswith((".clj", ".cljc", ".cljs"))
                                                  or path.lower() in {"readme.md", "readme", "readme.rst", "readme.txt"}):
                continue
            source = archive.extractfile(entry)
            if source is not None:
                files[path] = source.read().decode("utf-8")
    if not files:
        raise ValueError("Empty public snapshot")
    return files


def _terms(text: str) -> set[str]:
    return {word.removesuffix("s").removesuffix("ed").removesuffix("ing") for word in WORDS.findall(text.lower()) if word not in STOP}


# Layer 1
def _index(files: Mapping[str, str]) -> dict[str, dict[str, set[str]]]:
    index = {}
    for path, text in sorted(files.items()):
        if "/src/" not in path or not path.startswith(("components/", "bases/")):
            continue
        names = set(SYMBOLS.findall(text)) | set(KEYWORDS.findall(text))
        names.update(REFERENCES.findall(text))
        index[path] = {name: _terms(name) for name in sorted(names)}
    return index


# Layer 2
def search(files: Mapping[str, str], cards: Mapping[str, tuple[str, str]]) -> dict[str, list[dict[str, object]]]:
    """Return bounded retrieval leads per card. A match is never a gap verdict."""
    index = _index(files)
    vocabulary = {path: {term for terms in names.values() for term in terms} for path, names in index.items()}
    counts = Counter(term for terms in vocabulary.values() for term in terms)
    weights = {term: math.log1p(len(index) / count) for term, count in counts.items()}
    results = {}
    for key, (title, mechanism) in cards.items():
        primary = _terms(title)
        query = primary | _terms(mechanism)
        ranked = []
        for path, terms in vocabulary.items():
            if not primary & terms:
                continue
            hits = sorted(terms & query)
            score = sum(weights[t] * (TITLE_WEIGHT if t in primary else 1) for t in hits)
            strongest = max(sum(weights[t] for t in sorted(primary & tokens))
                            for tokens in index[path].values())
            ranked.append((-(score + PHRASE_WEIGHT * strongest) / math.log(VOCABULARY_SMOOTHING + len(terms)), path))
        matches: list[dict[str, object]] = []
        for _, path in sorted(ranked)[:MATCHES]:
            names = index[path]
            best = sorted(names, key=lambda n: (-len(names[n] & primary), -len(names[n] & query), n))
            matches.append({"path": path, "symbols": [n for n in best if names[n] & query][:SYMBOLS_PER_MATCH]})
        results[key] = matches
    return results
