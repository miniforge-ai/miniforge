# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Read a pinned public archive as data and rank Clojure implementation evidence."""
from __future__ import annotations

import gzip
import io
import math
import re
import tarfile
from collections import Counter
from collections.abc import Iterator
from collections.abc import Mapping
from pathlib import PurePosixPath
from typing import TypedDict

ARCHIVE_BYTES = 18_000_000
EXPANDED_BYTES = 96_000_000
SOURCE_BYTES = 512_000
IMPLEMENTATION_SUFFIXES = {".clj", ".cljc", ".cljs", ".py", ".rs", ".go", ".ts", ".tsx", ".js", ".jsx",
                           ".java", ".c", ".cc", ".cpp", ".h", ".cs", ".ex", ".exs", ".rb", ".swift",
                           ".kt", ".scala", ".sh", ".edn", ".yaml", ".yml", ".toml", ".sql"}
CLOJURE_SUFFIXES = (".clj", ".cljc", ".cljs")
OMISSION = "\n…\n"
MATCHES = 3
SYMBOLS_PER_MATCH = 4
CONTEXT_BEFORE = 64
CONTEXT_AFTER = 192
TITLE_WEIGHT = 3
PHRASE_WEIGHT = 5
VOCABULARY_SMOOTHING = 10
SYMBOLS = re.compile(r"\((?:defn-?|defmacro|defmulti|defmethod|defprotocol|defrecord|def)\s+(?:\^\{[^}]*\}\s+|\^\S+\s+)*([\w?!*.<>-]+)")
REFERENCES = re.compile(r"\bai\.miniforge\.[\w.-]+")
KEYWORDS = re.compile(r"(?<!:):{1,2}([a-z][\w.-]*(?:/[\w.-]+)?)")
WORDS = re.compile(r"[a-z]{3,}")
STOP = frozenset("the and with for using from into that this without when only are can each".split())


# Layer 0
class Match(TypedDict):
    path: str
    symbols: list[str]


class Trace(TypedDict):
    terms: list[list[str]]
    definitions: dict[str, str]


def _top_level_lists(text: str) -> Iterator[tuple[int, int]]:
    """Recognize plain list forms only. Stop at unsupported top-level reader syntax."""
    pairs = {"(": ")", "[": "]", "{": "}"}
    stack: list[str] = []
    start = 0
    for token in re.finditer(r'(?:;|#!)[^\r\n]*|"(?:\\.|[^"\\])*"|\\.|[^\s,]', text, re.DOTALL):
        value = token[0]
        if value.startswith((";", "#!")):
            continue
        if not stack:
            # A prefix such as #_, quote or reader conditional can change the next form.
            if value != "(":
                return
            start = token.start()
        if value in pairs:
            stack.append(pairs[value])
        elif value in (")", "]", "}"):
            if value != stack.pop():
                return
            if not stack:
                yield start, token.end()
        elif value in ('"', "\\"):
            return


def _function_span(text: str, name: str) -> tuple[int, int] | None:
    matches = [m for m in SYMBOLS.finditer(text) if m[1] == name]
    if len(matches) != 1:
        return None
    header = matches[0]
    if not text[header.end():header.end() + 1].isspace() or not header[0].startswith("(defn"):
        return None
    return next((span for span in _top_level_lists(text) if span[0] == header.start()), None)


def defined(text: str, name: str, excerpt: str | None = None) -> bool:
    """Require an unambiguous top-level function and its complete body in the excerpt."""
    span = _function_span(text, name)
    return span is not None and (excerpt is None or text[slice(*span)] in excerpt)


def indexable(path: str) -> bool:
    return (path.startswith(("components/", "bases/")) and "/src/" in path
            and path.lower().endswith(CLOJURE_SUFFIXES))


def _locations(text: str) -> dict[str, int]:
    """Prefer definitions over incidental mentions of the same symbol."""
    offsets: dict[str, int] = {}
    for pattern, group in ((SYMBOLS, 1), (REFERENCES, 0), (KEYWORDS, 1)):
        for match in pattern.finditer(text):
            offsets.setdefault(match[group], match.start(group))
    return offsets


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
            if entry.size > SOURCE_BYTES or not (PurePosixPath(path).suffix.lower() in IMPLEMENTATION_SUFFIXES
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
def visible_context(text: str, symbols: list[str], excerpt: str) -> bool:
    """Require the original neighborhood of each lexical hit, clipped only at file boundaries."""
    offsets = _locations(text)
    for symbol in symbols:
        hit = offsets.get(symbol)
        if hit is None:
            return False
        context = text[max(0, hit - CONTEXT_BEFORE):hit + len(symbol) + CONTEXT_AFTER]
        if context not in excerpt:
            return False
    return bool(symbols)


def connected_definitions(files: Mapping[str, str], cards: Mapping[str, tuple[str, str]],
                          traces: list[Trace]) -> dict[str, list[Match]]:
    """Match product terms to implementation paths without consulting card identities or ratings."""
    results: dict[str, list[Match]] = {}
    for key, (title, mechanism) in cards.items():
        words = _terms(title + " " + mechanism)
        matches: list[Match] = []
        for trace in traces:
            if all(words.intersection(group) for group in trace["terms"]):
                for path, symbol in trace["definitions"].items():
                    present = indexable(path) and defined(files.get(path, ""), symbol)
                    matches.append({"path": path, "symbols": [symbol] if present else []})
        results[key] = matches
    return results


def _index(files: Mapping[str, str]) -> dict[str, dict[str, set[str]]]:
    index = {}
    for path, text in sorted(files.items()):
        if not indexable(path):
            continue
        names = _locations(text)
        index[path] = {name: _terms(name) for name in sorted(names)}
    return index


def _excerpt(text: str, symbols: set[str], limit: int, required: set[str]) -> str:
    if len(text) <= limit or not (symbols or required):
        return text[:limit]
    offsets = _locations(text)
    windows = sorted(span for name in required if (span := _function_span(text, name)))
    remaining = limit + len(OMISSION) - sum(end - start + len(OMISSION) for start, end in windows)
    if remaining < 0:
        # An oversized trace stays unresolved. Keep ordinary lexical coverage.
        return _excerpt(text, symbols | required, limit, set())
    for name in sorted(symbols, key=lambda name: offsets[name]):
        hit = offsets[name]
        if any(start <= hit < end for start, end in windows):
            continue
        cost = len(name) + len(OMISSION)
        if cost <= remaining:
            windows.append((hit, hit + len(name)))
            remaining -= cost
    if not windows:
        return text[:limit]
    padding = remaining // len(windows)
    expanded = []
    for left, right in windows:
        width = right - left + padding
        start = max(0, min(left - padding // 4, len(text) - width))
        expanded.append((start, start + width))
    spans: list[tuple[int, int]] = []
    for start, end in sorted(expanded):
        if spans and start <= spans[-1][1]:
            start, previous = spans.pop()
            end = max(previous, end)
        spans.append((start, end))
    return OMISSION.join(text[start:end] for start, end in spans)


# Layer 2
def excerpts(files: Mapping[str, str], leads: Mapping[str, list[Match]], limit: int,
             connected: Mapping[str, list[Match]]) -> dict[str, str]:
    """Share each selected file's budget across the matches for all cards."""
    symbols: dict[str, set[str]] = {}
    required: dict[str, set[str]] = {}
    for matches in leads.values():
        for match in matches:
            symbols.setdefault(match["path"], set()).update(match["symbols"])
    for matches in connected.values():
        for match in matches:
            required.setdefault(match["path"], set()).update(match["symbols"])
    return {path: _excerpt(text, symbols.get(path, set()), limit, required.get(path, set()))
            for path, text in files.items()}


def search(files: Mapping[str, str], cards: Mapping[str, tuple[str, str]]) -> dict[str, list[Match]]:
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
        matches: list[Match] = []
        for _, path in sorted(ranked)[:MATCHES]:
            names = index[path]
            best = sorted(names, key=lambda n: (-len(names[n] & primary), -len(names[n] & query), n))
            matches.append({"path": path, "symbols": [n for n in best if names[n] & query][:SYMBOLS_PER_MATCH]})
        results[key] = matches
    return results
