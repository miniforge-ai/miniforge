<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): back up an unparseable .cursor/mcp.json before replacing it

## Overview

`write-cursor-mcp-config!` adds the artifact server to a project's
`.cursor/mcp.json`. When the existing file is not a JSON object, it now
copies the file to `mcp.json.unparseable.bak` before replacing it.

## Motivation

A parse failure of the existing file was read as `{}`, and the file was
then overwritten. A user's malformed `mcp.json` was destroyed without
notice. Session cleanup later deletes the file when it ends up empty.
An artifact session runs unattended, so it cannot stop and ask; it
keeps a copy instead.

## Changes in detail

- `read-cursor-mcp-config` returns the JSON object, `{}` for a blank
  file, or nil for anything else.
- Anything else covers three cases: text that does not parse, JSON of
  another type, and content after the first JSON object.
- For the nil case the file is copied once to
  `mcp.json.unparseable.bak`, with its permissions, and then replaced.
  An earlier backup is never overwritten.
- A blank file holds nothing to keep, so it is replaced with no backup.
- A valid file is merged as before.

## Testing plan

`write-cursor-mcp-config-preserves-unparseable-test` covers five cases:

1. An unparseable file is backed up.
2. A second bad file does not replace the first backup.
3. A file with content after its first JSON object is backed up.
4. A blank file gets no backup.
5. A valid file is merged with no backup.

The test errors against the previous code. The namespace runs 35 tests
and 186 assertions with no failures.

## Deployment plan

No configuration change. A project whose `.cursor/mcp.json` is
malformed gains one untracked file, `.cursor/mcp.json.unparseable.bak`.

## Related issues/PRs

Based on `main`. No dependencies.

## Checklist

- [x] Regression test fails before the fix and passes after it
- [x] Merged with current `main`
- [ ] CI green on the final head
- [ ] Review threads resolved
