<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): release reads the gateway's evidence only once it has drained

## Overview

The gateway sidecar's release now stops the sidecar before it reads the gateway's evidence lines, and keeps them
only when the gateway drained. The gateway's last line is `{:model-gateway/drained true :model-gateway/requests N}`
(#3330). Release keeps the lines only when that line ends the output and exactly N request lines precede it. Without
it, the evidence is marked missing with `:not-drained`; with a different count, with `:count-mismatch`. The
executor also gives the gateway its drain time in the gateway's config file. This is N11-delta-2 §5.8.4, §5.8.9 and
§5.8.10 as #3359 amends them. Stacked on #3348.

## Motivation

Review of #3348 found that release read the lines while the gateway still ran. The gateway writes a request's line
when its relay finishes, so a request in flight at the read lost its line, and release still reported the list as
whole. Stopping first gives the gateway its drain. The count then shows whether every line was read: a missing last
line shows the gateway did not drain, and a wrong count shows a line was lost, to a failed write or to a line that
did not read as EDN.

## Changes in Detail

1. `gateway`:
   1. `drain-ms`: the drain time a sidecar gets, the declaration's `:drain-ms` (§5.8.1), else
      `default-drain-ms`, 5000. This is the one value: `gateway-config` writes it into the gateway's config file
      as `:drain-ms`, and the gateway program has no value of its own (#3330).
   2. `stop-grace-s`: the `stop` grace in whole seconds, a second longer than the drain, rounded up, so the
      gateway's own wait ends before the runtime kills it. 6 s for 5000 ms.
   3. `evidence` now returns the evidence entry: `{:evidence/model-gateway lines}` when the drained line ends the
      output and its count equals the request lines before it, else the unavailable marker with `:not-drained`, or
      with `:count-mismatch` and both counts. Neither the ready line nor the drained line is a request line. The
      last line is read as written, before unreadable and ready lines are dropped, so a drained line that any
      line follows, a blank one included, does not end the output and gives `:not-drained`. Only the line end
      that closes the output is dropped before the split. A line counts only when it reads as exactly one EDN form:
      one that holds two, such as a drained line with a request line after it, is unreadable, as a line that does not
      read is.
2. `oci-cli/process`: `exit-failure`, the data a failed runtime call's exit code means: `:timed-out` with its
   timeout, `:interrupted`, `:capture-limit`, or `:runtime-failed` with the code. `read-evidence` uses it for both
   `stop` and `logs`; the mapping for `logs` is unchanged.
3. `gateway-sidecar`:
   1. `start!`'s record carries `:drain-ms`, the value the sidecar's config holds.
   2. `read-evidence` stops the owned sidecar by id with `stop -t <grace>`, then reads its stdout with `logs`. The
      stop's runtime timeout is the grace plus `default-release-timeout-ms`; no literal is added. A stop that fails,
      or a record without a drain time, which is not stopped, leaves no drained line, so it gives `:not-drained`.
      A failed stop adds its own failure under `:stop` (`:runtime-failed` with the exit code, or `:timed-out` with
      the stop's timeout), with none of its stderr, so the release log tells a stop the runtime could not make
      from a gateway that did not drain. The sidecar is removed after it either way.
   3. `release!` passes the record's `:drain-ms`.
4. `specs/normative/N11-delta-2-egress-control.md`, Annex A: the model gateway bullet says `release!` stops the
   sidecar before it reads the evidence, gives the stop's grace and the drained-line and count checks, and names where
   the drain time comes from.
5. `llm/backends.edn`: the `:claude` backend's `:gateway` map declares `:drain-ms 5000`, the value `drain-ms` reads,
   and the map's comment says what it is. `default-drain-ms` stays the named fallback for a declaration without one.
   Annex A says the map's `:drain-ms` is 5000.

The order on release is the one §5.8.9 sets: the capsule is removed first, then the sidecar is stopped, read and
removed. Removing the capsule is `release-environment!`'s step, which S2b-3 wires; this PR covers the sidecar's
part of that order.

## Testing Plan

1. Executor tests on the JVM, against a fake runtime whose gateway writes its drained line once stopped:
   1. Release runs `stop -t 6`, `logs` and `rm -f`, in that order, by the id of the sidecar that carries the label,
      and the stop's runtime timeout is 6000 ms plus the release timeout.
   2. A gateway that writes no drained line gives `:not-drained`. One whose count is above the request lines (2
      with one line) or below them (0 with one line) gives `:count-mismatch` with both counts. Each release still
      removes the sidecar, the network and the directory.
   3. A record without `:drain-ms` is not stopped, gives `:not-drained`, and its sidecar is removed. A stop that
      exits 1 gives `:not-drained` with `:stop {:reason :runtime-failed :exit 1}`, and one that times out gives
      `:stop {:reason :timed-out :ms 126000}`, the stop's own timeout. Neither copies the stop's stderr, and both
      remove the sidecar.
   4. A declaration's `:drain-ms` of 12500 is in the record and gives `stop -t 14` with a 14000 ms grace in the
      timeout. The gateway's config carries the declared value, and the fallback without one.
   5. `evidence` keeps the lines with the drained line last, including none with a count of 0. It gives
      `:not-drained` for empty output, the ready line alone, request lines without a drained line, and a request
      line, an unreadable line, a ready line or a blank line after the drained line, and `:count-mismatch` for a
      count above or below the lines read. A drained line with a request line after it on the same line gives
      `:not-drained`, and two request lines on one line before a drained count of 2 give `:count-mismatch` with 0
      lines.
   6. The earlier release tests pass unchanged apart from the order assertion: another acquisition's record
      reads nothing, unreadable logs are marked missing, a failed release keeps the evidence, and release finishes
      under an interrupt.
2. Mutants, each failing the tests: no stop before `logs`, a grace equal to the drain, a stop timeout not derived
   from the grace, the record's `:drain-ms` ignored, the config's `:drain-ms` not from the declaration, the
   declared `:drain-ms` ignored, no drained-line check, no count check, the stop's cause dropped, the stop's
   timeout reported as the release timeout, the last line taken after unreadable and ready lines are dropped,
   `str/split-lines` in place of the split that keeps trailing blank lines, and a line read as its first form only.
3. A probe on Podman 5 on macOS ran the real `start!` and `release!` with the gateway program from #3330, the
   gateway image, a local stub upstream that holds each request for 30 s, a client container on the gateway
   network, and a fake credential:
   1. With a request held at the stub, the client container was removed, as `release-environment!` removes the
      capsule first, and then `release!` ran. It took 1172 ms and returned the one request line, reason
      `client-closed`, as whole evidence: the drained line came last with a count of 1.
   2. With a request held and the sidecar killed (`podman kill`) before `release!`, release returned
      `:not-drained` and still removed the sidecar and the network.
   3. Nothing carrying the probe's label was left after either case.
4. `backend-gateway-test` (llm): the `:claude` declaration's `:drain-ms` is 5000.

## Deployment Plan

No runtime change: nothing calls `start!` or `release!` yet.

Merge order: this PR merges right after #3348, and S2b-3, the first caller of `start!` and `release!`, stacks on it.
So no caller reaches main without this fix. When #3348 merges, this PR is retargeted to main. Main came in
through #3342, with #3311's `:gateway` map, and that map now declares `:drain-ms 5000`, with its llm test. #3384, the
backends.edn schema, closes the `Gateway` map, so it needs `[:drain-ms {:optional true} pos-int?]`, or backends.edn
with the field fails to load. If #3384 merges first without the entry, this PR adds it when it takes main.
`default-drain-ms` stays the named fallback for a declaration without `:drain-ms`.

## Related Issues/PRs

1. #3359, merged: the spec of the drain, the drained line, the drain time in the config, and the stop before the read,
   and Annex A on main. Each gateway PR updates Annex A for what it adds.
2. #3348: the sidecar's start and release. This PR is stacked on it and closes its known limit.
3. #3330: the gateway program's drain on the stop signal and its drained line.
4. #3311: the `:claude` backend's `:gateway` map, which gets `:drain-ms`.
5. #3265: runs the agent CLI in the capsule. The gateway supplies its credential.
6. #3384: the backends.edn schema, whose closed `Gateway` map needs the `:drain-ms` entry this PR adds.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] No new message
- [ ] Every Copilot finding fixed or answered
