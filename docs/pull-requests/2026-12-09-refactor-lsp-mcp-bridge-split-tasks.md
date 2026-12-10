<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(lsp-mcp-bridge): split tasks.clj into three-layer namespaces

## Overview

`bases/lsp-mcp-bridge/src/ai/miniforge/lsp_mcp_bridge/tasks.clj` held 27
definitions whose same-file call graph is seven layers deep. The
stratified-design budget is three (SL003), and the commit hook rejects any
edit to the file until it is split. This PR moves the definitions into four
namespaces of at most three layers each. No definition's code changes.

## Motivation

PR #2548 fixes how `lsp:setup` reads and writes client configs in this file.
A review finding on it asks that its new error messages come from a message
catalog (localization, dewey 050). That fix edits `tasks.clj`, so it cannot
be committed while the file fails SL003. The #2548 PR doc lists this split
as its follow-up.

## Changes in Detail

1. `toml.clj` (new): `toml-escape`, `toml-string`, `toml-array`,
   `toml-inline-table`, `remove-toml-block` and `append-toml-block`.
2. `config_file.clj` (new): `read-json-file` and `write-json-file`.
3. `client_config.clj` (new): each client's server entry and config path,
   `render-codex-mcp-block`, the three `setup-*` writers and
   `print-config-preview`.
4. `tasks.clj` keeps name resolution, the display helpers, `status`,
   `install`, the `lsp:setup` client registry and `setup`. The bb tasks and
   `cli/main.clj` call only `status`, `install` and `setup`, which stay.
5. Every definition carries `^{:stratum n}`. References to a moved
   definition now go through its namespace alias.

## Testing Plan

1. Every top-level form of the old file, read with `*read-eval*` false,
   equals one form in the four new files, and the reverse (27 each). The
   comparison normalizes `#()` argument gensyms and the new alias prefixes.
   The only metadata added is `:stratum`.
2. stratum-lint and clj-kondo report nothing on the four files.
3. `bb lsp:setup` with no arguments prints the three config previews.
4. The bridge base's tests pass in the commit hook.

## Deployment Plan

No behavior change; nothing to deploy.

## Related Issues/PRs

1. Unblocks #2548.

## Checklist

- [x] Definitions moved unchanged (form comparison above)
- [x] Each new namespace within three layers
- [x] PR document added
