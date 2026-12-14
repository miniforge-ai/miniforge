<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): under require-governed, no LLM client starts an agent CLI on the host

## Overview

A user config with `[:execution :require-governed?]` true refuses any run that is not governed. Commands that
are not runs ignored it: `mf tui` (chat, fleet triage, PR decomposition), `mf web` (PR chat and summary) and
`mf scan --semantic` make their own LLM clients and started `codex` or `claude` on the host, with the
operator's file and network reach. An operator who sets the config expects no unisolated agent.

Now every client `llm/create-client` makes under that config is marked `:require-governed?`. A marked client
refuses any call that would start its agent CLI on the host, the way a governed run's client does (#2847):
a failed response, type `:unauthorized`, subtype `:anomalies.llm/host-exec-refused`, before anything starts.
Its message, from the llm catalog, names the config and says HTTP backends (anthropic-api, openai-api) are
not refused. A call whose exec functions all run in a task capsule is not refused.

Without the config nothing changes.

## Motivation

This is item 6 of the Known Limits in #2847. The operator decided these commands refuse under the config,
failing closed like runs.

## Changes in Detail

1. llm `create-client` reads `config/user-config-requires-governed?` and marks the client's config with
   `:require-governed? true` when it holds. The llm component now depends on config (config does not depend
   on llm).
2. `governed/host-exec-refusal` refuses a call when the client is governed or marked this way, the backend
   runs a CLI, and some exec function the call may use is not a capsule one. A governed client keeps the
   governed run's message; a client marked only by the config gets `:client.system/host-cli-config-refused`.
3. `llm/mock-client` gets a mock stream exec function (`completion/mock-stream-exec-fn`) as well as its
   mock exec function, so a mock client starts no process on either path: before, a streamed call on a mock
   client started the host `claude`. Both functions take the outputs in turn. Only then can `mock-client`
   drop the mark, which it does: without that, every test that uses it would fail on a machine whose user
   config requires governed execution.
4. The mark is set where clients are made, not in each command. `tui-views/interface.clj` (7 layers) and
   `main/commands/scan.clj` (6 layers) are over the layer budget on main (SL003), so the pre-commit stratum
   gate refuses any edit to them until they are split. Marking at `create-client` covers their clients
   without touching them, and covers any other client made under the config.

Clients this now refuses under the config, beyond runs: the TUI's chat, triage and decompose clients (codex);
`web/github` `ask-claude`, behind PR chat and summary (claude); `mf scan --semantic` (codex);
`bb policy:calibrate` (the calibration model's backend); the deliberation lab's adapter (claude). A run's
clients were already refused or governed.

## Known Limits

1. The TUI, web and scan backends are fixed (codex, claude, codex). Under the config these features are
   refused outright; the operator cannot switch them to an HTTP backend. Letting them follow the configured
   backend is separate work.
2. The TUI makes its clients once, at first use. A config change while it runs applies after a restart.
3. `mf doctor` still runs `<cli> --version` on the host, in any mode, outside any client (#2847 Known
   Limit 5). It reads the version only, with no model call.
4. The host backend preflight (`preflight/cli-required-backend-stamp`, which runs a real model call on
   the host) skips only a governed client, not one marked only by the config. Every caller marks the client
   governed first under the config (`allowed-mode!` returns `:governed`), or refuses the run.
5. A test that gives `create-client` its own `:exec-fn` (not `mock-client`) is refused on a machine whose
   user config requires governed execution, unless it sets the config for itself as the tests here do. The
   pipeline tests already depend on that config the same way, through
   `runner-environment/refuse-local-when-governed-required!`.
6. Two host starts of an agent CLI outside an llm client have no production caller, and neither this PR
   nor #2847 refuses them: `self-healing/stream_recovery.clj` `execute-resume!` (`claude --resume`), and
   the self-healing shell workarounds (`workaround_detector.clj`; one runs `opencode auth login`), reached
   only through `agent/core.clj` `DefaultExecutor`, which nothing outside tests creates. #2930 tracks the
   workarounds' own defects.
7. The auto-resume launcher (`resume_launcher.clj`) starts `mf resume` with no execution mode. Under the
   config, the resumed run is refused or governed (`allowed-mode!`). A governed run without the config
   resumes locally (#2848).

## Testing Plan

### New tests

1. `llm.governed-client-test/test-a-config-that-requires-governed-refuses-every-host-cli`, with host starts
   replaced by a recorder that throws before anything runs: under the config, a client of every CLI
   backend refuses `complete` and `complete-stream`, starts nothing, and carries the config message; an
   HTTP backend client is not refused; a mock client is not refused and starts nothing, buffered or
   streamed; a governed client keeps the governed message; a client with a capsule exec function runs in
   the capsule.
2. `test-local-cli-calls-still-start-the-host-cli` now sets the config to not require governed, so it does
   not depend on the machine's config.
3. `cli.web.github-test/ask-claude-refused-under-a-config-that-requires-governed-test`: `ask-claude` returns
   `{:success false}` with the config message, and its exec functions (which throw) are never called. The
   existing isolation test sets the config to not require governed.
4. `tui-views.require-governed-test`: under the config, a chat message gets the refusal naming the config in
   the chat, and the exec functions are never called; without it, the call reaches them.
5. `llm.interface-test/multi-response-test`: a mock client's streamed call takes one output and buffered
   calls after it the next ones; a streamed call with a non-zero exit fails.

### Counts and mutants

One run, after merging current main through #2847, covered the 3 changed test namespaces and 8 related
ones (llm interface, codex network access, claude buffered output, HTTP providers, usage ledger, system
prompt, tui-views handlers, the CLI's governed client test): 220 tests, 1050 assertions, 0 failures,
0 errors.

Each mutant below was run against the 3 changed test namespaces, and each failed them. The tests stub
`config/user-config-requires-governed?` with `constantly`, so none reads a real config file; the reader
itself is tested in the config component.

1. `config-requires-governed?` always false.
2. `config-requires-governed?` inverted.
3. A config-marked client treated as governed, so it gets the governed run's message.
4. `create-client` never sets `:require-governed?`.
5. `mock-client` keeps the mark.
6. `mock-client` without its mock stream function (run against `llm.governed-client-test` only, where host
   starts are recorded, so no real CLI starts).
7. The mock stream function writes no line.
8. The mock stream function takes two outputs per call.
9. The mock stream function reports exit 0 whatever the output's exit.
10. The mock stream function keeps its own output counter.

## Deployment Plan

No change without the config. With it, the commands above report the refusal instead of starting a host CLI.

## Related Issues/PRs

1. #2847 (stacked on it): the governed mark and the refusal.
2. #2848: resume of a governed run without the flag.
3. #2930: the self-healing shell workarounds.

## Checklist

1. [x] Refusal returned as data, with its message from the catalog.
2. [x] Behavior without the config unchanged, and tested.
