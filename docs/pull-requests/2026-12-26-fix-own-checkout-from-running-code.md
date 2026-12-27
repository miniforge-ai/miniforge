<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): miniforge's own checkout is the one its running code was loaded from

## Overview

An agent session's MCP context server and PreToolUse hook commands run from miniforge's own checkout when there is
one (`bb --config <root>/bases/mcp-context-server/bb.edn …` and `bb --config <root>/bb.edn … miniforge`), and from
the installed `mf` binary otherwise. `own-checkout/find-root` chose that checkout by walking up from the directory
miniforge runs in (`user.dir`). It now walks up from the directory its own source was loaded from
(`own-checkout/code-dir`), so the checkout is the one whose code is running. The directory miniforge runs in plays
no part. When the code was not loaded from a file (a jar, an uberjar or a native image), there is no own checkout
and the installed binary is used.

## Motivation

The context server and hook commands should come from the code that is running, so they match it whatever
directory a run starts in. An installed binary then always uses itself.

## Changes in Detail

1. `own_checkout.clj`:
   1. `own-source`, new: this namespace's source path on the classpath.
   2. `code-dir`, new: the directory `own-source` was loaded from, when its resource URL is a `file:` URL; else nil.
   3. `find-root` walks up from `code-dir` instead of `user.dir`, and returns nil when `code-dir` is nil. What it
      accepts on the way up is unchanged: a `bb.edn` whose `:tasks` has `miniforge`, next to
      `bases/mcp-context-server/bb.edn`.
2. `cli_config.clj` is unchanged. `bb miniforge` and `bb dogfood` started from a miniforge worktree load that
   worktree's code, so they still get its context server and hook commands. The context server still starts
   through Babashka alone, with no Java.

## Testing Plan

1. `artifact_session_command_test.clj`: `resolve-from` now sets where the code was loaded from (it redefines
   `own-checkout/code-dir`) instead of setting `user.dir`. The existing cases run unchanged against it: a user
   repository's `bb.edn`, an unparseable `bb.edn`, a checkout without the server config, miniforge's `bb.edn` above
   a user one, and the installed `mf` and `miniforge` binaries.
2. New, `test-a-checkout-miniforge-runs-in-is-not-its-own`: given `user.dir` set to a directory shaped as
   miniforge's checkout, and code not loaded from a file, both commands resolve to the installed `mf`.
3. New, `test-the-code-dir-is-where-this-namespace-was-loaded-from`: `code-dir` is the directory of this
   namespace's source file, and nil for a `jar:` URL or a missing resource.
4. `projects/miniforge/test/…/context_server_start_integration_test.clj` passes unchanged: the server command from
   this checkout starts the context server with no Java.
5. Mutants, each failing the tests above:
   1. `find-root` starting from `user.dir` again.
   2. `code-dir` accepting any URL protocol.

## Deployment Plan

No configuration. An installed binary always uses itself. A run from a source checkout uses that checkout.

## Related Issues/PRs

None.

## Checklist

- [x] Apache header on every Clojure source
- [x] Tests for the change, with mutants that fail them
