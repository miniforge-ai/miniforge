<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: mf webhook serve runs workflow triggers from GitHub webhooks

## Overview

Adds the intake's HTTP listener and `mf webhook serve`, a long-running command that feeds signed
GitHub webhooks into `workflow/create-event-trigger`.

## Motivation

`create-event-trigger` had no caller; nothing in miniforge started a workflow from an outside event.

## Changes in Detail

1. `webhook-intake/listener/start!`: http-kit on 127.0.0.1 unless a host is given, bodies capped at
   5 MiB, refuses to start without a webhook secret; stop waits up to 5 s for requests in flight.
   Both limits are configuration (item 8).
   GitHub cannot send a custom token header, so the signature is the token required for a public
   bind (the dashboard's rule from #2096 and #2226).
2. `mf webhook serve --triggers rules.edn --secret-file F [--host] [--port]`: rules use
   `create-event-trigger`'s `{:triggers [...]}` format. Each must be a map `:on` an event type the
   intake publishes (`:pr/merged`, `:pr/opened`, `:pr/ci-failed`), name its `:repo` (a rule without
   one would act on every repository delivering to the hook), name a keyword `:run :workflow-id`, and
   when given have a `:branch-pattern` that compiles and `:match` and `:run :input-from-event` maps
   (`webhook-triggers` namespace). Any other rule would fail only when an event matches it, with the
   listener running. The secret comes only from `--secret-file`: not argv, which other users can
   read, nor an environment variable, which every subprocess of a triggered workflow would inherit.
   A trigger or secret file that cannot be read is reported like a missing one (exit 1), not as an
   uncaught `IOException` (the secret's refusal is `:webhook/secret-required`, item 8). The trigger
   subscribes before the intake starts listening, so no
   delivery is accepted with no trigger; on SIGINT/SIGTERM the intake stops first, then the trigger,
   which waits for its runs (item 7). Runs still running when that wait ends are printed by workflow
   (`:webhook/runs-unfinished`) and the shutdown hook returns.
   The intake and the trigger share one event stream with bounded retention. Each triggered run gets
   what `mf run` passes `run-pipeline`, from the same `workflow-runner.context` functions
   (`webhook-serve/run-options`): an event stream of its own, as `mf run` creates one for its run,
   with the same bounded retention, the loaded workflow's LLM client, the acting operator resolved as
   the run starts, `:require-operator?` when config sets it, and an artifact store of its own.
   A stream keeps a sequence counter for each workflow id that publishes on it and never drops one,
   so runs on the shared stream would each leave a counter, and one per DAG sub-workflow, for the
   server's life. A run's own stream, with its counters, is freed once nothing that could still
   publish on it holds it, so no counter goes while a late publisher could number another event.
   The store opens
   after every step that can refuse the run, and `release-run!` closes it when the run ends, as
   `mf run` closes its store, so the store's cache of artifact contents does not outlive the run.
   The close runs on a thread of its own, and `release-run!` waits for it through any interrupt and
   sets the interrupt again after. A stop that cancels the run while its store closes would
   otherwise end the store's bounded wait for queued writes, and the stop would count the run
   finished with writes still queued.
   An installation that refuses unowned `mf run` runs refuses unowned triggered runs too.
3. `bb.edn`: the `miniforge` task's classpath includes the component's resources (#2266 adds its
   `src`), so `bb miniforge` loads.
4. The intake interface exports `sign` for clients and tests.
5. `workflow/trigger.clj` split for rule 210: `event-value`, `matches-trigger?` and `extract-input`
   move unchanged to `workflow/trigger-match`, so `trigger.clj` keeps three layers. Its unused
   `create-merge-trigger` is removed; the interface's goes through `configurable`.
6. `create-event-trigger` kept every run's future until it stopped, and a finished future keeps the
   final execution context `run-pipeline` returned. It now drops finished futures as each new run
   starts, and `fire-workflow` returns nil. Its opts may hold `:prepare-run-opts`, a
   `(fn [workflow opts])` that returns the options for one run of the loaded workflow,
   `:release-run-opts`, a `(fn [run-opts])` called with those options when the run ends however it
   ends, and `:on-run-failure`, a `(fn [run-spec throwable])` called when loading, preparing, running
   or releasing throws. `mf webhook serve` prints that failure (`:webhook/run-failed`) and keeps serving.
   Without the hook the throw ends the run as before. The hook is also called when the run returns
   a context `workflow/run-outcome` classes `:failed`, as `mf run` does for its failure event: the
   runner's execution boundary returns one when a phase throws, and `:completed-with-warnings`
   counts too. Its throwable is an ex-info whose message joins the messages of the context's
   `:execution/errors` ("Workflow failed" when there are none) and whose data holds the run's id,
   status and errors. Without the hook such a run is not reported.
7. Stopping a trigger only cancelled its futures. A cancelled future reports done at once while its
   body may still be releasing a worktree or capsule or closing its artifact store. `stop-trigger!`
   now cancels each run, then waits up to `:run-stop-timeout-ms` (20 s, in
   `config/workflow/trigger/defaults.edn`, read when the trigger is created, item 8) for runs already
   running to end, signalled by each run body's own `finally`. It returns the run-specs of runs
   still running at the deadline. A run cancelled before its body begins never runs it, so it does
   not hold up the wait. A run joins the trigger's runs in the same step that checks the trigger
   still admits runs, and its task is submitted only after it joined; `stop-runs!` closes admission
   and takes the runs in one `reset-vals!`. Unsubscribing does not wait for a callback
   `event-stream/publish!` already started, so such a callback can reach the trigger after the
   stop; its run is refused, cancelled and never begins, and the stop's report stays true.
8. The listener's limits are configuration (rule 007). `config/webhook-intake/listener.edn` holds
   `:webhook-intake/stop-timeout-ms` (5000) and `:webhook-intake/max-body-bytes` (5 MiB), checked
   against `listener-config/config-schema`: positive ints, the body limit at most 25 MiB, which
   covers GitHub's 25 MB payload cap. `start!` reads them through `listener-config/stop-timeout-ms`
   and `max-body-bytes`. The `default-` defs apply only when the resource is absent. A present file
   is read with `config/load-config-resource`; one that is not an EDN map throws an `:invalid-input`
   anomaly naming the file and the parse error (`:intake/config-unreadable`), and one that fails
   its schema throws one whose message (`:intake/config-invalid`) names each failing key from
   malli's humanized errors. `listener-config/load-config` checks it before `start!` binds a port.
   `workflow/trigger-defaults/load-defaults` does the same for `:trigger/defaults`
   (`:trigger/defaults-unreadable`, also when the key is missing, and `:trigger/defaults-invalid`,
   also when its value is not a map), and `create-event-trigger` reads it once,
   before it subscribes, so a bad file refuses the trigger and the stop reads no config.
   `mf webhook serve` creates the trigger and then the intake before it accepts a delivery, so
   either bad file refuses the start through its `:invalid-input` catch (`:webhook/start-refused`).
   That message no longer ends with the `--secret-file` hint; a missing or unreadable secret file
   is now its own refusal, `:webhook/secret-required`, checked before anything starts. The
   component's `deps.edn` now names `config`, `malli` and `slingshot`, which its source requires.
9. `mf webhook serve` prints the URL it listens on through `webhook-serve/listening-url`, which
   puts an IPv6 literal in brackets: `--host ::1` prints `http://[::1]:8788/webhooks/github`, not
   `http://::1:8788/...`, which is not a URL. A zone ID's `%` is written `%25` (RFC 6874), so
   `fe80::1%en0` prints `[fe80::1%25en0]`. Hostnames and IPv4 addresses go in as given, and a host
   already in brackets is not bracketed again.
10. On SIGINT or SIGTERM, `mf webhook serve` stops through its shutdown hook and the process exits
    130 or 143 (128 plus the signal's number); the command's docstrings now say so.

## Known limits

Triggered runs do not get `mf run`'s per-run manifest and event drain, and each matching event
starts its workflow at once with no concurrency limit. Both are fixed inside `create-event-trigger`.
The operator and LLM backend are resolved as each run starts, not at startup, so a misconfiguration
shows as a printed failure per run. Keep trigger rules narrow (`:repo`, `:branch-pattern`).
A run that ignores interruption, or whose cleanup outlasts the stop wait, is printed and then cut
off when the process exits. An event whose callback reaches the trigger after it stopped starts no
run and prints nothing. The runner's execution boundary records a phase that throws an `ex-info`
with the printed `ex-data` as the error message (`{}` when the data is empty), so the printed reason
for such a failure says little; `mf run`'s failure event carries the same text. Each run's stream
has the default file sink, which, as in `mf run`, starts the background pass that deletes event
files older than 7 days, so the server runs that pass once per triggered run.
Triggers see only the server's stream, where the intake publishes. An event a triggered run publishes
goes to that run's own stream, so no trigger rule fires on it.

## Testing Plan

`listener-test`: refuses a blank secret, tells http-kit to bind 127.0.0.1, signed and unsigned
deliveries over real HTTP. `webhook-serve-test`: rule validation (event type, repo, pattern,
workflow id type, `:match` and `:input-from-event` shape), exit 1 without a file, with a bad,
missing or unreadable file, or without a readable secret file; end to end, a signed delivery POSTed
to the running intake reaches the stream the trigger subscribes to (trigger stubbed, stream without
sinks) and the trigger is handed `run-options` and `release-run!` and no shared event stream or
artifact store; `run-options-test`: the workflow's client, the operator and `:require-operator?`
from config, the trigger's options, a new event stream and artifact store for each run, and a
refusal, with no store opened, when config requires an operator and names none;
`triggered-runs-leave-no-counters-on-the-server-stream-test`: three runs the real trigger starts from
events on the server's stream, each numbering two workflows' events as a run with a DAG child does,
leave that stream's counters, fences and subscribers as they were, each on a stream of its own. With
the shared stream restored, the server's stream keeps six counters and this test has 3 failures,
`run-options-test` 2 and the wiring test 1; `release-run-test`: the run's store is closed on a thread
the run's interrupt does not reach, and the interrupt is set again after; `release-run-outlasts-a-late-cancel-test`: a
cancel that lands while the close waits for a queued write does not cut that wait short, and the
release returns after the write drains; `report-run-failure-test`: the workflow and reason are printed.
The unreadable-file test asserts its premise and runs neither case when it fails, so as root it
fails at once instead of passing vacuously or starting the real listener and blocking forever.
`trigger-test`: `fire-workflow` applies `:prepare-run-opts`, returns nil, hands a throw from the run
or from `:prepare-run-opts` to `:on-run-failure`, and rethrows without one; it calls
`:release-run-opts` with the run's options after a run that returns and after one that throws, and
not when `:prepare-run-opts` refused the run; `handle-trigger-event` drops a finished run;
`stop-runs!` returns only after a cancelled run's own cleanup ends, returns a run that ignores
interruption when the wait ends, and a run cancelled before it begins never runs; the shipped
trigger defaults pass their schema. `stop-refuses-a-run-it-did-not-take-test` holds an event callback,
through promises, after it made its run and before the run joined, and stops the trigger: the stop reports
nothing, the run ends `:cancelled` and its workflow never runs. `fire-workflow-reports-a-failed-context-test`:
the failed context the runner's execution boundary returns when a phase throws reaches `:on-run-failure`
with the error's message and the errors, one with no errors reads "Workflow failed", and completed and
cancelled contexts report nothing. With each fix reverted, its regression tests fail: the admission
test 2 failures, the failed-context test 1, the late-cancel test 2 and `release-run-test` 1.
`stop-all-reports-unfinished-runs-test`: runs still running after the wait are printed by workflow, and
nothing is printed when all ended. With these fixes, every webhook-intake test namespace, `trigger-test`
and `webhook-serve-test` pass.

`listener-config-test`: the shipped listener file passes its schema and is what loads, a configured
value wins over the fallback and silent config gets the fallbacks, and the schema rejects zero, a body
limit over the ceiling, a string and an unknown key. `start-uses-configured-limits-test`: with a
256-byte limit configured, the merged fixture gets 413 and a 2-byte body reaches the handler (401),
and stop hands http-kit the configured wait. Five mutants each fail a test: `start!` ignoring either
configured value, either lookup ignoring config, and the schema without its ceiling.
`load-config-test` and `trigger-defaults-test`: a value failing each schema (a zero, a body limit over
the ceiling, an unknown key) throws an `:invalid-input` anomaly whose message names the key; so does
a file that is malformed EDN or not a map, naming the file and the error (for the trigger defaults,
also a file without `:trigger/defaults` or with a non-map value); an absent file gives the defaults.
`start-refuses-a-bad-config-test`: the listener refuses before `run-server` is called.
`trigger-reads-its-defaults-at-creation-test`: a bad defaults file refuses the trigger before it
subscribes, and the stop reads no config. `bad-config-refuses-the-start-test`: a
file of each kind that fails its schema or is malformed EDN makes `mf webhook serve` print
`start-refused` and exit 1 with no port bound. Restoring the fail-open read gives 12 failures and
errors for the listener reader and 13 for the trigger reader; restoring the silent schema fallback
gives 10 and 9; reading the defaults again at the stop gives 1, and reading them only at the stop 5.
`listening-url-test`: an IPv4 address and a hostname go in as given; `::1` and `::` are bracketed and
`java.net.URI` reads the port and host back; `fe80::1%en0` prints `[fe80::1%25en0]`; `[::1]` is not
bracketed twice. Dropping the brackets fails 7 assertions, bracketing every host 3, bracketing an
already bracketed host 1, and leaving the zone ID's `%` unescaped 1.

`webhook-serve-smoke-test` (projects/miniforge/test, run by `bb test:integration`) runs
`mf webhook serve` as a Babashka child process on the `miniforge` bb task's classpath, with a
`MINIFORGE_HOME` of its own and `--port 0`. A signed delivery starts a triggered run of the shipped
`minimal-test` workflow, through the real listener, trigger, workflow loader, `run-options` (LLM
client, operator, event stream, transit artifact store) and `release-run!`. Only
`runner/run-pipeline` is replaced: the fake run blocks until interrupted, then cleans up for 1.5 s
and saves an artifact to its run's store. `artifact/close-store` is wrapped to record what it
returns. With the run in flight the test sends SIGTERM and checks that the process exits within the
shipped stop waits (5 s and 20 s) plus 10 s, with status 143. It also checks that the hook printed
`:webhook/stopping`, that the run recorded its cancellation, that its artifact is on disk, that the
store's close returned true, and that the port binds again. Every wait has a bound, and a child that
outlives the test is killed. Removing the shutdown hook fails 4 assertions; a stop that does
not wait for its runs fails 3.

## Deployment Plan

Configure a GitHub webhook with content type `application/json` and the shared secret (kept in a
file readable only by the operator), pointed at a tunnel or reverse proxy in front of the loopback
listener.

## Related Issues/PRs

- #2266 (merged, was this PR's base): the `webhook-intake` component.

## Checklist

- [x] Stratum lint, clj-kondo and commit budgets pass; the PR budget is over and the body carries an override
- [ ] Copilot review comments answered
