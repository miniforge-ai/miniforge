"""An independent Python model of hookc's decision order (DESIGN.md), used to predict run or skip per payload.

It shares no code with hookc: Python's json and tomllib parse, and the strictness rules are restated here."""
import json
import re
import tomllib

MAX_STDIN = 4 * 1024 * 1024
MAX_DEPTH = 64
# The runtime rows (DESIGN.md, Events and runtimes), restated: (runtime, event member, native event, kind, tool path,
# {field: [paths]}).
_TOOL = {"command": ["tool_input.command"], "file_path": ["tool_input.file_path"]}
_AGY = {"command": ["toolCall.args.CommandLine"], "file_path": ["toolCall.args.TargetFile", "toolCall.args.AbsolutePath"]}
ROWS = []
for rt in ("claude-code", "codex"):
    ROWS += [(rt, "hook_event_name", "PreToolUse", "pre-tool", "tool_name", _TOOL),
             (rt, "hook_event_name", "PostToolUse", "post-tool", "tool_name", _TOOL),
             (rt, "hook_event_name", "UserPromptSubmit", "prompt", None, {"prompt": ["prompt"]})]
ROWS += [
    ("gemini-cli", "hook_event_name", "BeforeTool", "pre-tool", "tool_name", _TOOL),
    ("gemini-cli", "hook_event_name", "AfterTool", "post-tool", "tool_name", _TOOL),
    ("gemini-cli", "hook_event_name", "BeforeAgent", "prompt", None, {"prompt": ["prompt"]}),
    ("cursor", "hook_event_name", "preToolUse", "pre-tool", "tool_name", {"command": ["tool_input.command"]}),
    ("cursor", "hook_event_name", "postToolUse", "post-tool", "tool_name", {"command": ["tool_input.command"]}),
    ("cursor", "hook_event_name", "beforeShellExecution", "pre-tool", None, {"command": ["command"]}),
    ("cursor", "hook_event_name", "beforeReadFile", "pre-tool", None, {"file_path": ["file_path"]}),
    ("cursor", "hook_event_name", "afterFileEdit", "post-tool", None, {"file_path": ["file_path"]}),
    ("cursor", "hook_event_name", "beforeSubmitPrompt", "prompt", None, {"prompt": ["prompt"]}),
    ("antigravity", "hookEventName", "PreToolUse", "pre-tool", "toolCall.name", _AGY),
    ("antigravity", "hookEventName", "PostToolUse", "post-tool", "toolCall.name", _AGY),
    ("antigravity", "hookEventName", "PreInvocation", "prompt", None, {"prompt": ["lastUserInput"]}),
]
ABSENT, DOUBT = object(), object()
# POSIX ERE patterns used by test/hookc.toml, restated as Python regexes over code points.
ERE_TO_PY = {
    "rm[^[:alnum:]_-]*-": r"rm[^0-9A-Za-z_-]*-",
    r"(^|/)\.env": r"(^|/)\.env",
}


class Obj(dict):
    """A JSON object that remembers which keys appeared more than once."""

    def __init__(self, pairs):
        super().__init__()
        self.dups = set()
        for k, v in pairs:
            if k in self:
                self.dups.add(k)
            self[k] = v


class Untrusted(Exception):
    pass


def regex_hit(pattern, value):
    """hookc matches a regex as a whole string or line by line (REG_NEWLINE), so ^ also matches after a newline."""
    py = ERE_TO_PY[pattern]
    return bool(re.search(py, value) or re.search(py, value, re.M))



def triggered(entry, value):
    """Step 7: any contains substring or regex trigger hits the field value."""
    return any(s in value for s in entry.get("contains", [])) or any(regex_hit(p, value) for p in entry.get("regex", []))


def _reject_constant(name):
    raise Untrusted(name)


def _check(v, depth):
    """Depth and lone surrogates, over keys and values."""
    if isinstance(v, (dict, list)):
        depth += 1
        if depth > MAX_DEPTH:
            raise Untrusted("depth")
        items = v.items() if isinstance(v, dict) else enumerate(v)
        for k, x in items:
            if isinstance(k, str):
                _check(k, depth)
            _check(x, depth)
    elif isinstance(v, str) and any(0xD800 <= ord(c) <= 0xDFFF for c in v):
        raise Untrusted("surrogate")


def member(obj, key):
    """(found, value); found is None for a duplicated key."""
    if not isinstance(obj, Obj) or key not in obj:
        return False, None
    if key in obj.dups:
        return None, None
    return True, obj[key]


def load_entries(path):
    with open(path, "rb") as f:
        return tomllib.load(f)


def resolve(doc, path):
    """ABSENT, DOUBT or the decoded string."""
    cur = doc
    for key in path.split("."):
        if not isinstance(cur, Obj) or cur.dups:
            return DOUBT
        if key not in cur:
            return ABSENT
        cur = cur[key]
    if not isinstance(cur, str) or "\0" in cur:
        return DOUBT
    return cur


def event_row(doc, entry):
    """The row the payload's event resolves to, or None when unknown."""
    field = entry["field"]
    hits = [r for r in ROWS if entry.get("runtime", r[0]) == r[0]
            and isinstance(doc.get(r[1]), str) and doc[r[1]] == r[2]]
    if not hits:
        return None
    sig = {(r[3], r[4], tuple(r[5].get(field, []))) for r in hits}
    return hits[0] if len(sig) == 1 else None


def parse(raw):
    """The payload as a trusted JSON object, or None for any doubt (steps 1 and 2)."""
    try:
        text = raw.decode("utf-8")
        if text.startswith("\ufeff"):
            return None
        doc = json.loads(text, object_pairs_hook=Obj, parse_constant=_reject_constant)
        _check(doc, 0)
    except (ValueError, Untrusted, RecursionError):
        return None
    return doc if isinstance(doc, Obj) and not doc.dups else None


def tool_gate(doc, entry, tool_path):
    """"run" on a doubtful tool name, "skip" for an unlisted tool, None when the tool does not decide."""
    if not tool_path or "tools" not in entry:
        return None
    tool = resolve(doc, tool_path)
    if tool is ABSENT or tool is DOUBT:
        return "run"
    return None if tool in entry["tools"] else "skip"


def decide(raw, entry):
    doc = None if entry is None or len(raw) > MAX_STDIN else parse(raw)
    row = None if doc is None else event_row(doc, entry)
    if row is None:
        return "run"
    _, _, native, kind, tool_path, fields = row
    if "event" in entry and entry["event"] not in (kind, native):
        return "run"
    gated = tool_gate(doc, entry, tool_path)
    if gated:
        return gated
    return field_decision(entry, [resolve(doc, p) for p in fields.get(entry["field"], [])])


def field_decision(entry, values):
    """Steps 6 and 7: a doubtful or absent field runs; otherwise a trigger hit runs and a miss skips."""
    if any(v is DOUBT for v in values):
        return "run"
    values = [v for v in values if v is not ABSENT]
    if not values:
        return "run"
    return "run" if any(triggered(entry, v) for v in values) else "skip"
