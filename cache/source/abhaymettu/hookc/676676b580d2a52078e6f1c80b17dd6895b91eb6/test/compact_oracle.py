"""An independent Python model of `hookc compact` (filter and --hook), independent of the C code, written from DESIGN.md."""
import json
import re
import sys

MAX_BYTES = 4 * 1024 * 1024
MAX_DEPTH = 64
MODES = ("auto", "pytest", "cargo", "jest", "make", "diff")

GUARD_WORDS = [w.encode() for w in (
    "error", "fail", "fatal", "panic", "exception", "traceback", "assert", "abort", "warn", "denied",
    "refused", "not found", "no such", "cannot", "can't", "unable", "invalid", "undefined", "unexpected",
    "segmentation", "core dumped", "killed", "signal", "timeout", "timed out", "exit", "expected",
    "mismatch", "conflict", "deprecat", "critical", "missing", "broken", "leak", "overflow", "violation",
)]
GUARD_MARKS = [m.encode("utf-8") for m in ("✗", "✕", "✘", "×", "❌")]

LOCKFILES = {
    b"package-lock.json", b"npm-shrinkwrap.json", b"yarn.lock", b"pnpm-lock.yaml", b"bun.lock",
    b"Cargo.lock", b"poetry.lock", b"Pipfile.lock", b"uv.lock", b"go.sum", b"Gemfile.lock",
    b"composer.lock", b"flake.lock",
}
GENERATED_SUFFIXES = (b".min.js", b".min.css", b".map")

CSI = re.compile(rb"\x1b\[[\x30-\x3f]*[\x20-\x2f]*[\x40-\x7e]")
OSC = re.compile(rb"\x1b\](?s:.*?)(?:\x07|\x1b\\)")
ESC_OTHER = re.compile(rb"\x1b[\x20-\x2f]*[\x30-\x7e]")
PROGRESS_MARK = re.compile(rb" +\[ *[0-9]{1,3}%\]$")
PYTEST_PROGRESS = re.compile(rb"[^ \t]+ +[.s]+(?: +\[ *[0-9]{1,3}%\])?$")


def strip_escapes(data):
    out = bytearray()
    i = 0
    n = len(data)
    while i < n:
        j = data.find(b"\x1b", i)
        if j < 0:
            out += data[i:]
            break
        out += data[i:j]
        nxt = data[j + 1:j + 2]
        if nxt == b"[":
            m = CSI.match(data, j)
        elif nxt == b"]":
            m = OSC.match(data, j)
        else:
            m = ESC_OTHER.match(data, j)
        if m:
            i = m.end()
        else:
            out.append(0x1B)
            i = j + 1
    return bytes(out)


def has_guard(line, ignore_flags=False):
    if ignore_flags:
        line = re.sub(rb"(?<![^ \t])-[^ \t]*", lambda m: b" " * len(m.group(0)), line)
    low = line.lower()
    if any(w in low for w in GUARD_WORDS) or any(m in line for m in GUARD_MARKS):
        return True
    in_path = False
    n = len(line)
    for i, b in enumerate(line):
        if b == 0x20 or b == 0x09:
            in_path = False
        elif b == 0x2E or b == 0x2F:
            in_path = True
        elif b == 0x3A and in_path and i + 1 < n and 0x30 <= line[i + 1] <= 0x39:
            return True
    return False


def _starts(t, prefixes):
    return any(t.startswith(p) for p in prefixes)


def _cargo_progress(line, t):
    return _starts(t, [p.encode() for p in (
        "Compiling ", "Checking ", "Downloaded ", "Downloading ", "Fresh ", "Updating ", "Locking ",
        "Adding ", "Blocking ", "Building ", "Documenting ")])


def _pytest_pass(line, t):
    if b"::" not in line:
        return False
    body = PROGRESS_MARK.sub(b"", line, count=1)
    return body.endswith(b" PASSED")


def _compile_cmd(line, t):
    return _starts(t, [p.encode() for p in ("cc ", "gcc ", "clang ", "c++ ", "g++ ", "clang++ ")]) and (
        b" -c " in line or b" -o " in line)


CLASSES = [
    ("cargo-progress", "cargo", _cargo_progress),
    ("cargo-test-ok", "cargo", lambda line, t: line.startswith(b"test ") and line.endswith(b" ... ok")),
    ("pytest-pass", "pytest", _pytest_pass),
    ("pytest-progress", "pytest", lambda line, t: PYTEST_PROGRESS.match(t) is not None),
    ("pip-progress", "pytest", lambda line, t: _starts(t, [p.encode() for p in (
        "Collecting ", "Downloading ", "Using cached ", "Requirement already satisfied: ",
        "Installing collected packages: ")])),
    ("jest-pass", "jest", lambda line, t: _starts(t, [b"\xe2\x9c\x93 ", b"\xe2\x88\x9a ", b"PASS "])),
    ("npm-noise", "jest", lambda line, t: _starts(line, [p.encode() for p in (
        "npm http ", "npm timing ", "npm sill ", "npm verb ", "npm info ")])),
    ("make-dir", "make", lambda line, t: line.startswith(b"make") and (
        b": Entering directory " in line or b": Leaving directory " in line)),
    ("make-quiet", "make", lambda line, t: _starts(t, [p.encode() for p in (
        "CC ", "CXX ", "LD ", "AR ", "AS ", "GEN ", "CCLD ", "CXXLD ", "INSTALL ", "RANLIB ", "HOSTCC ",
        "LINK ")])),
    ("compile-cmd", "make", _compile_cmd),
]


def line_key(line, mode):
    t = line.lstrip(b" \t")
    for name, cls_mode, shape in CLASSES:
        if mode != "auto" and mode != cls_mode:
            continue
        if shape(line, t):
            if has_guard(line, ignore_flags=(name == "compile-cmd")):
                return ("text", line)
            return ("class", name)
    return ("text", line)


def split_lines(data):
    """(lines, terminated): every piece after splitting on LF and CR, guard pieces kept."""
    parts = data.split(b"\n")
    terminated = parts[-1] == b""
    if terminated:
        parts.pop()
    lines = []
    for part in parts:
        pieces = [p for p in part.split(b"\r") if p]
        if not pieces:
            lines.append(b"")
            continue
        lines.extend(p for p in pieces[:-1] if has_guard(p))
        lines.append(pieces[-1])
    return lines, terminated


def collapse_diffs(lines):
    out = []
    i = 0
    n = len(lines)
    while i < n:
        if not lines[i].startswith(b"diff --git "):
            out.append(lines[i])
            i += 1
            continue
        j = i + 1
        while j < n and not lines[j].startswith(b"diff --git "):
            j += 1
        section = lines[i:j]
        i = j
        head = section[0]
        k = head.rfind(b" b/")
        generated = False
        if k >= 0:
            path = head[k + 3:]
            last = path.rsplit(b"/", 1)[-1]
            generated = last in LOCKFILES or path.endswith(GENERATED_SUFFIXES)
        plus = next((x for x in range(1, len(section)) if section[x].startswith(b"+++ ")), None)
        if generated and plus is not None:
            hunks = section[plus + 1:]
            if len(hunks) >= 4:
                added = sum(1 for h in hunks if h.startswith(b"+"))
                deleted = sum(1 for h in hunks if h.startswith(b"-"))
                marker = b"[... %d lines of generated diff collapsed (+%d -%d) ...]" % (len(hunks), added, deleted)
                section = section[:plus + 1] + [marker]
        out.extend(section)
    return out


def collapse_runs(lines, keys):
    out = []
    i = 0
    n = len(lines)
    while i < n:
        j = i + 1
        while j < n and keys[j] == keys[i]:
            j += 1
        run = j - i
        if run >= 4:
            marker = b"[... %d similar lines collapsed ...]" % (run - 2)
            replaced = sum(len(x) + 1 for x in lines[i + 1:j - 1])
            if len(marker) + 1 < replaced:
                out.extend([lines[i], marker, lines[j - 1]])
                i = j
                continue
        out.extend(lines[i:j])
        i = j
    return out


def compact(data, mode="auto"):
    if mode not in MODES:
        raise ValueError(mode)
    if len(data) > MAX_BYTES or b"\x00" in data:
        return data
    try:
        data.decode("utf-8")
    except UnicodeDecodeError:
        return data
    lines, terminated = split_lines(strip_escapes(data))
    if mode in ("auto", "diff"):
        lines = collapse_diffs(lines)
    lines = collapse_runs(lines, [line_key(x, mode) for x in lines])
    out = b"\n".join(lines)
    if terminated and lines:
        out += b"\n"
    return out


class Num(str):
    """A JSON number kept as its source text."""


class Obj(list):
    """A JSON object as an ordered list of (key, value) pairs; repeated keys survive."""


class Reject(Exception):
    pass


NUM_TEXT = re.compile(r"-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][-+]?[0-9]+)?\Z")


def _number(text):
    if not NUM_TEXT.match(text):
        raise Reject("number")
    return Num(text)


def _constant(name):
    raise Reject(name)


_DECODER = json.JSONDecoder(object_pairs_hook=Obj, parse_float=_number, parse_int=_number,
                            parse_constant=_constant)


def _check(v, depth):
    if isinstance(v, Num):
        return
    if isinstance(v, Obj):
        depth += 1
        if depth > MAX_DEPTH:
            raise Reject("depth")
        for k, x in v:
            _check(k, depth)
            _check(x, depth)
    elif isinstance(v, list):
        depth += 1
        if depth > MAX_DEPTH:
            raise Reject("depth")
        for x in v:
            _check(x, depth)
    elif isinstance(v, str) and any(0xD800 <= ord(c) <= 0xDFFF for c in v):
        raise Reject("surrogate")


def strict_object(data):
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        raise Reject("utf8")
    if text.startswith("﻿"):
        raise Reject("bom")
    try:
        v = _DECODER.decode(text)
    except (ValueError, RecursionError):
        raise Reject("json")
    if not isinstance(v, Obj):
        raise Reject("top level")
    _check(v, 0)
    return v


def has_repeat(obj):
    keys = [k for k, _ in obj]
    return len(keys) != len(set(keys))


def esc(s):
    out = ['"']
    for c in s:
        o = ord(c)
        if c == '"':
            out.append('\\"')
        elif c == "\\":
            out.append("\\\\")
        elif c == "\b":
            out.append("\\b")
        elif c == "\f":
            out.append("\\f")
        elif c == "\n":
            out.append("\\n")
        elif c == "\r":
            out.append("\\r")
        elif c == "\t":
            out.append("\\t")
        elif o < 0x20:
            out.append("\\u%04x" % o)
        else:
            out.append(c)
    out.append('"')
    return "".join(out)


def ser(v):
    if isinstance(v, Num):
        return str(v)
    if isinstance(v, str):
        return esc(v)
    if v is True:
        return "true"
    if v is False:
        return "false"
    if v is None:
        return "null"
    if isinstance(v, Obj):
        return "{" + ",".join(esc(k) + ":" + ser(x) for k, x in v) + "}"
    return "[" + ",".join(ser(x) for x in v) + "]"


def hook(payload, mode="auto"):
    if len(payload) > MAX_BYTES:
        return b""
    try:
        top = strict_object(payload)
    except Reject:
        return b""
    if has_repeat(top):
        return b""
    members = dict(top)
    if members.get("hook_event_name") != "PostToolUse" or members.get("tool_name") != "Bash":
        return b""
    resp = members.get("tool_response")
    if not isinstance(resp, Obj) or has_repeat(resp):
        return b""
    fields = dict(resp)
    changed = False
    new = Obj()
    for k, v in resp:
        if k in ("stdout", "stderr") and isinstance(v, str) and not isinstance(v, Num):
            c = compact(v.encode("utf-8"), mode).decode("utf-8")
            changed = changed or c != v
            v = c
        new.append((k, v))
    if not any(isinstance(fields.get(k), str) and not isinstance(fields.get(k), Num)
               for k in ("stdout", "stderr")):
        return b""
    if not changed:
        return b""
    reply = ('{"hookSpecificOutput":{"hookEventName":"PostToolUse","updatedToolOutput":'
             + ser(new) + "}}\n")
    return reply.encode("utf-8")


def _selfcheck():
    run = b"".join(b"Compiling x\n" for _ in range(6))
    assert compact(run) == b"Compiling x\n[... 4 similar lines collapsed ...]\nCompiling x\n"
    assert compact(run, "pytest") == b"Compiling x\n[... 4 similar lines collapsed ...]\nCompiling x\n"
    assert compact(b"".join(b"Compiling %d\n" % i for i in range(6)), "pytest").count(b"\n") == 6
    assert compact(b"Compiling x\n" * 3) == b"Compiling x\n" * 3
    g = b"Compiling a\nCompiling b\nCompiling c\nerror: no\nCompiling d\nCompiling e\n"
    assert compact(g) == g
    assert compact(b"\x1b[31mred\x1b[0m\n") == b"red\n"
    assert compact(b"\x1b[\x01x\n") == b"\x1b[\x01x\n"
    assert compact(b"a\r\nb\rwarn\rc") == b"a\nwarn\nc"
    assert compact(b"x\xff\n") == b"x\xff\n"
    assert compact(b"a\x00\x1b[0m") == b"a\x00\x1b[0m"
    diff = (b"diff --git a/yarn.lock b/yarn.lock\n--- a/yarn.lock\n+++ b/yarn.lock\n@@ -1 +1 @@\n"
            b"+a\n+b\n-c\n d\n")
    assert compact(diff) == (b"diff --git a/yarn.lock b/yarn.lock\n--- a/yarn.lock\n+++ b/yarn.lock\n"
                             b"[... 5 lines of generated diff collapsed (+2 -1) ...]\n")
    same = b"\n".join(b"same line %d" % 0 for _ in range(10)) + b"\n"
    assert compact(same) == b"same line 0\n[... 8 similar lines collapsed ...]\nsame line 0\n"
    body = {"hook_event_name": "PostToolUse", "tool_name": "Bash",
            "tool_response": {"stdout": "Compiling x\n" * 6, "n": 1.5, "stderr": ""}}
    out = hook(json.dumps(body).encode())
    assert out == (b'{"hookSpecificOutput":{"hookEventName":"PostToolUse","updatedToolOutput":'
                   b'{"stdout":"Compiling x\\n[... 4 similar lines collapsed ...]\\nCompiling x\\n",'
                   b'"n":1.5,"stderr":""}}}\n'), out
    raw = (b'{"hook_event_name":"PostToolUse","tool_name":"Bash","tool_response":'
           b'{"stdout":"' + b"Compiling x\\n" * 6 + b'","n":1.50e0}}')
    assert b'"n":1.50e0}' in hook(raw)
    assert hook(b'{"hook_event_name":"PostToolUse","tool_name":"Bash","tool_response":{"stdout":"hi"}}') == b""
    dup = raw.replace(b'"n":1.50e0', b'"stdout":"x"')
    assert hook(dup) == b""
    assert hook(raw.replace(b"Compiling x", b"\\ud800")) == b""
    assert hook(b"\xef\xbb\xbf" + raw) == b""


if __name__ == "__main__":
    _selfcheck()
    print("compact_oracle: ok", file=sys.stderr)
