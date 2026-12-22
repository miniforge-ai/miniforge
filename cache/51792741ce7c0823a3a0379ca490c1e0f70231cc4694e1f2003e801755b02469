"""An independent Python model of `hookc prefix-audit` (instruction files and traces), independent of the C code, written from DESIGN.md."""
import json
import re
import sys

MAX_FILE = 4 * 1024 * 1024
MAX_LINE = 64 * 1024 * 1024
MAX_DEPTH = 64
PRESETS = {"anthropic": (0.10, 1.25), "openai": (0.10, 1.00), "gemini": (0.10, 1.00)}


class Num(str):
    """A JSON number kept as its source text."""


class Obj(list):
    """A JSON object as an ordered list of (key, value) pairs; repeated keys survive."""

    def first(self, key):
        for k, v in self:
            if k == key:
                return True, v
        return False, None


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
    if text.startswith("\ufeff"):
        raise Reject("bom")
    try:
        v = _DECODER.decode(text)
    except (ValueError, RecursionError):
        raise Reject("json")
    if not isinstance(v, Obj):
        raise Reject("top level")
    _check(v, 0)
    return v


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
    """Compact JSON, members in order, cache_control left out at any depth."""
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
        return "{" + ",".join(esc(k) + ":" + ser(x) for k, x in v if k != "cache_control") + "}"
    return "[" + ",".join(ser(x) for x in v) + "]"


# ---- instruction-file scanner (bytes) ----

DIGITS = b"0123456789"
HEX = b"0123456789abcdefABCDEF"
ALNUM = b"0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
LETTERS = ALNUM[10:]
WHITESPACE = b" \t\n\r\v\f"
GIT_CODES = (b"?? ", b" M ", b"M  ", b"MM ", b"A  ", b"AM ", b" D ", b"D  ", b"R  ", b"UU ")


def _digits(d, p, n):
    return p + n <= len(d) and all(c in DIGITS for c in d[p:p + n])


def _iso(d, p):
    shape = "DDDD-DD-DDTDD:DD"
    if p > 0 and d[p - 1] in DIGITS:
        return 0
    if p + len(shape) > len(d):
        return 0
    for i, s in enumerate(shape):
        c = d[p + i]
        if s == "D":
            if c not in DIGITS:
                return 0
        elif c != ord(s):
            return 0
    end = p + len(shape)
    if end < len(d) and d[end] == 0x3A and _digits(d, end + 1, 2):
        end += 3
    return end - p


def _clock(d, p):
    if p > 0 and d[p - 1] in DIGITS:
        return 0
    if not (_digits(d, p, 2) and p + 8 <= len(d) and d[p + 2] == 0x3A and _digits(d, p + 3, 2)
            and d[p + 5] == 0x3A and _digits(d, p + 6, 2)):
        return 0
    if p + 8 < len(d) and d[p + 8] in DIGITS:
        return 0
    return 8


def _uuid(d, p):
    if p + 36 > len(d):
        return 0
    for i in range(36):
        c = d[p + i]
        if i in (8, 13, 18, 23):
            if c != 0x2D:
                return 0
        elif c not in HEX:
            return 0
    if p > 0 and d[p - 1] in ALNUM:
        return 0
    if p + 36 < len(d) and d[p + 36] in ALNUM:
        return 0
    return 36


def _epoch(d, p):
    if d[p] not in DIGITS or (p > 0 and d[p - 1] in DIGITS):
        return 0
    e = p
    while e < len(d) and d[e] in DIGITS:
        e += 1
    if e - p not in (10, 13) or not 15 <= int(d[p:p + 2]) <= 20:
        return 0
    return e - p


def _pid(d, p):
    if d[p:p + 3].lower() != b"pid":
        return 0
    if p > 0 and d[p - 1] in LETTERS:
        return 0
    q = p + 3
    seps = 0
    while seps < 2 and q < len(d) and d[q] in b" :=#":
        q += 1
        seps += 1
    e = q
    while e < len(d) and d[e] in DIGITS:
        e += 1
    return e - p if e - q >= 2 else 0


def _tmp(d, p):
    for prefix in (b"/tmp/", b"/var/tmp/"):
        if d.startswith(prefix, p):
            break
    else:
        return 0
    e = p + len(prefix)
    while e < len(d) and d[e] not in WHITESPACE and d[e] not in b"'\")`":
        e += 1
    for run in re.findall(rb"[0-9A-Za-z]+", d[p + len(prefix):e]):
        if len(run) >= 6 and any(c in DIGITS for c in run) and any(c in LETTERS for c in run):
            return e - p
    return 0


def _git(d, p):
    if p > 0 and d[p - 1] != 0x0A:
        return 0
    for code in GIT_CODES:
        if d.startswith(code, p) and p + 3 < len(d) and d[p + 3] not in b" \t\n\r\v\f":
            e = d.find(b"\n", p)
            return (len(d) if e < 0 else e) - p
    return 0


def scan(d):
    """[(kind, start, end)] left to right, resuming after each match."""
    spans = []
    p = 0
    n = len(d)
    while p < n:
        for kind, fns in (("timestamp", (_iso, _clock)), ("uuid", (_uuid,)), ("epoch", (_epoch,)),
                          ("pid", (_pid,)), ("tmp-path", (_tmp,)), ("git-status", (_git,))):
            length = 0
            for fn in fns:
                length = fn(d, p)
                if length:
                    break
            if length:
                spans.append((kind, p, p + length))
                p += length
                break
        else:
            p += 1
    return spans


def _text_report(data):
    spans = scan(data)
    findings = []
    for kind, s, e in spans:
        line_start = data.rfind(b"\n", 0, s) + 1
        findings.append({"kind": kind, "line": data.count(b"\n", 0, s) + 1, "col": s - line_start + 1,
                         "offset": s, "text": data[s:e].decode("utf-8")})
    report = {"mode": "text", "bytes": len(data), "stable_prefix_bytes": spans[0][1] if spans else len(data),
              "findings": findings}
    return (1 if findings else 0), report


# ---- traces ----

def _request(line):
    """(model or None, [tool strings], [(label, bytes)] segments) for one request line."""
    obj = strict_object(line)
    if not isinstance(obj, Obj) or len({k for k, _ in obj}) != len(obj):
        raise Reject("repeated key")
    has_m, messages = obj.first("messages")
    if not has_m:
        has_m, messages = obj.first("contents")
    if not (has_m and isinstance(messages, list) and not isinstance(messages, Obj)):
        raise Reject("no messages")
    has_t, tools = obj.first("tools")
    if has_t and (not isinstance(tools, list) or isinstance(tools, Obj)):
        raise Reject("tools")
    has_s, system = obj.first("system")
    if not has_s:
        has_s, system = obj.first("systemInstruction")
    if has_s and (not isinstance(system, (str, list)) or isinstance(system, Num)):
        raise Reject("system")
    _, model = obj.first("model")
    segs = []
    tool_strs = []
    if has_t:
        for j, t in enumerate(tools):
            b = (ser(t) + "\n").encode("utf-8")
            tool_strs.append(b)
            segs.append(("tools[%d]" % j, b))
    if has_s:
        segs.append(("system", (ser(system) + "\n").encode("utf-8")))
    for k, m in enumerate(messages):
        segs.append(("messages[%d]" % k, (ser(m) + "\n").encode("utf-8")))
    return (model if isinstance(model, str) and not isinstance(model, Num) else None), tool_strs, segs


def _segment_at(segs, pos):
    start = 0
    for label, b in segs:
        if pos < start + len(b):
            return label
        start += len(b)
    raise AssertionError("offset past request")


def _lcp(a, b):
    n = min(len(a), len(b))
    if a[:n] == b[:n]:
        return n
    lo, hi = 0, n
    while lo < hi:
        mid = (lo + hi) // 2
        if a[:mid + 1] == b[:mid + 1]:
            lo = mid + 1
        else:
            hi = mid
    return lo


def _volatile(cur, prev, pos):
    for buf in (cur, prev):
        for kind, s, e in scan(buf):
            if s <= pos < e:
                return kind
    return None


def _trace_report(lines, pricing, rd, wr):
    reqs = []
    for line in lines:
        if len(line) > MAX_LINE:
            raise Reject("line size")
        model, tools, segs = _request(line)
        reqs.append((model, tools, segs, b"".join(b for _, b in segs)))
    invalidations = []
    sum_l = sum_i = total = 0
    prev = None
    for i, (model, tools, segs, c) in enumerate(reqs):
        total += len(c)
        if prev is not None:
            pmodel, ptools, psegs, pc = prev
            differ = model is not None and pmodel is not None and model != pmodel
            L = 0 if differ else _lcp(pc, c)
            I = min(len(pc), len(c))
            sum_l += L
            sum_i += I
            if L < I:
                seg_c = _segment_at(segs, L)
                seg_p = _segment_at(psegs, L)
                if differ:
                    cause = "model-change"
                elif seg_c.startswith("tools[") or seg_p.startswith("tools["):
                    same = sorted(tools) == sorted(ptools)
                    cause = "tool-reorder" if same else "tool-change"
                elif seg_c == "system" or seg_p == "system":
                    cause = "system-edit"
                else:
                    cause = "history-edit"
                invalidations.append({"turn": i + 1, "offset": L, "segment": seg_c, "cause": cause,
                                      "volatile": _volatile(c, pc, L), "lost_bytes": I - L})
        prev = (model, tools, segs, c)
    uncached = total - sum_l
    ideal_uncached = total - sum_i
    actual = rd * sum_l + wr * uncached
    ideal = rd * sum_i + wr * ideal_uncached
    name, r, w = pricing
    report = {"mode": "trace", "requests": len(reqs), "invalidations": invalidations, "bytes_total": total,
              "hit_bytes": sum_l, "ideal_hit_bytes": sum_i, "uncached_bytes": uncached,
              "ideal_uncached_bytes": ideal_uncached, "reuse": (sum_l / sum_i) if sum_i else None,
              "cost_multiplier": (actual / ideal) if ideal else None,
              "pricing": {"name": name, "read": r, "write": w}}
    return (1 if invalidations else 0), report


def _pricing(name, read, write):
    if name not in PRESETS:
        raise ValueError(name)
    if read is None and write is None:
        return (name,) + PRESETS[name]
    base = PRESETS["anthropic"]
    return ("custom", base[0] if read is None else read, base[1] if write is None else write)


def audit(data, pricing="anthropic", read=None, write=None):
    name, r, w = p = _pricing(pricing, read, write)
    first = data.split(b"\n", 1)[0]
    is_trace = False
    try:
        obj = strict_object(first)
        keys = [k for k, _ in obj]
        key = "messages" if "messages" in keys else "contents"
        found, v = obj.first(key)
        if len(set(keys)) == len(keys) and isinstance(v, list) and not isinstance(v, Obj):
            is_trace = True
    except Reject:
        pass
    if is_trace:
        lines = [x for x in data.split(b"\n") if x]
        try:
            return _trace_report(lines, p, r, w)
        except Reject:
            return 2, None
    if len(data) > MAX_FILE or b"\x00" in data:
        return 2, None
    try:
        data.decode("utf-8")
    except UnicodeDecodeError:
        return 2, None
    return _text_report(data)


def _selfcheck():
    def spans(s):
        return [(k, s.encode()[a:b].decode()) for k, a, b in scan(s.encode())]

    assert spans("at 2026-12-03T10:15:30 and 10:15:30 x") == [
        ("timestamp", "2026-12-03T10:15:30"), ("timestamp", "10:15:30")]
    assert spans("2026-12-03T10:15 12:00 x 123:45:67") == [("timestamp", "2026-12-03T10:15")]
    assert spans("id 123e4567-e89b-12d3-a456-426614174000.") == [("uuid", "123e4567-e89b-12d3-a456-426614174000")]
    assert spans("t=1700000000 u=17000000000 v=2100000000 w=1700000000123") == [
        ("epoch", "1700000000"), ("epoch", "1700000000123")]
    assert spans("PID: 4242 pid=7 Pid #12") == [("pid", "PID: 4242"), ("pid", "Pid #12")]
    assert spans("a /tmp/build-ab12cd34/x b /tmp/abcdefgh c /var/tmp/x9y8z7w6)") == [
        ("tmp-path", "/tmp/build-ab12cd34/x"), ("tmp-path", "/var/tmp/x9y8z7w6")]
    assert spans("?? new.txt\n M a\nok\nM  x") == [
        ("git-status", "?? new.txt"), ("git-status", " M a"), ("git-status", "M  x")]
    code, rep = audit(b"x\nbuilt 2026-12-03T10:15:30\n")
    assert code == 1 and rep == {"mode": "text", "bytes": 28, "stable_prefix_bytes": 8, "findings": [
        {"kind": "timestamp", "line": 2, "col": 7, "offset": 8, "text": "2026-12-03T10:15:30"}]}, rep
    assert audit(b"clean\n") == (0, {"mode": "text", "bytes": 6, "stable_prefix_bytes": 6, "findings": []})
    assert audit(b"a\x00b") == (2, None) and audit(b"a\xff") == (2, None)

    sysmsg = '"time 2026-12-03T10:1%d:00 now"'
    req = ('{"model":"m","system":%s,"messages":[{"role":"user","content":"hi","cache_control":{"type":"x"}}]}')
    t = (req % ('"time 2026-12-03T10:15:00 now"') + "\n\n" + req % ('"time 2026-12-03T10:16:00 now"') + "\n").encode()
    code, rep = audit(t)
    c0 = len('"time 2026-12-03T10:15:00 now"\n{"role":"user","content":"hi"}\n')
    assert code == 1
    assert rep["invalidations"] == [{"turn": 2, "offset": 21, "segment": "system", "cause": "system-edit",
                                     "volatile": "timestamp", "lost_bytes": c0 - 21}], rep
    assert rep["requests"] == 2 and rep["bytes_total"] == 2 * c0 and rep["hit_bytes"] == 21
    assert rep["ideal_hit_bytes"] == c0 and rep["reuse"] == 21 / c0
    assert rep["pricing"] == {"name": "anthropic", "read": 0.1, "write": 1.25}
    exp = (0.1 * 21 + 1.25 * (2 * c0 - 21)) / (0.1 * c0 + 1.25 * c0)
    assert abs(rep["cost_multiplier"] - exp) < 1e-12

    a = '{"model":"a","messages":[{"role":"user","content":"x"}]}\n'
    assert audit((a + a.replace('"a"', '"b"')).encode())[1]["invalidations"][0]["cause"] == "model-change"
    assert audit((a + a).encode()) == (0, audit((a + a).encode())[1]) and audit((a + a).encode())[1]["reuse"] == 1.0
    tt = '{"tools":[{"n":1},{"n":2}],"messages":[]}\n'
    rv = '{"tools":[{"n":2},{"n":1}],"messages":[]}\n'
    assert audit((tt + rv).encode())[1]["invalidations"][0]["cause"] == "tool-reorder"
    hs = '{"messages":[{"c":"a"},{"c":"b"}]}\n{"messages":[{"c":"a"},{"c":"z"}]}\n'
    assert audit(hs.encode())[1]["invalidations"][0] == {
        "turn": 2, "offset": 16, "segment": "messages[1]", "cause": "history-edit", "volatile": None,
        "lost_bytes": 4}
    assert audit(b'{"messages":[]}\n{"messages":1}\n') == (2, None)
    assert audit(b'{"messages":[]}\n{"messages":[],"tools":{}}\n') == (2, None)
    assert audit(b'{"messages":[]}\n{"messages":[],"system":"\\ud800"}\n') == (2, None)
    one = audit(b'{"messages":[1]}\n')[1]
    assert one["reuse"] is None and one["cost_multiplier"] == 1.0
    assert audit(b'{"messages":[]}\n', read=0.5)[1]["pricing"] == {"name": "custom", "read": 0.5, "write": 1.25}


if __name__ == "__main__":
    _selfcheck()
    print("audit_oracle: ok", file=sys.stderr)
