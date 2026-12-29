<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): archive two specs whose premises no longer hold

## Overview

Two work specs move to `work/archive/stale/`, where `work/README.md` puts "specs with outdated assumptions". Each
names code that has moved, and its goal no longer follows from the change it asks for. `work/QUEUE.md` is
regenerated with `bb work:queue`.

Base branch: `main`.

## Motivation

A dogfood run picks its spec from `work/`. A spec whose premise is gone sends the run after work that is done, or
that the normative specs now forbid.

### `migrate-runner-println-to-structured-logging`

- The spec asks for the `println` calls in `workflow/runner.clj` to become `log/warn` and `log/debug`. Its reason:
  "so they appear in the event stream and are visible to the TUI dashboard".
- `runner.clj` has no `println` now. #519 split it into smaller namespaces, and its calls moved with the code.
  They are in `runner_events.clj`, `runner_event_dispatch.clj`, and `boundary/runner_heartbeat.clj`,
  `boundary/runner_lifetime.clj` and `boundary/environment.clj`. Each prints a catalog message (`messages/t`).
- `log/warn` would not put them in the event stream. The logging component writes to stdout, stderr, file and fleet
  sinks. It does not depend on `event-stream`; `event-stream` depends on it. No logger on main is built with an
  event-stream sink.
- Several of these calls report that publishing to the event stream failed (`publication-failure`,
  `publish-via-websocket!`, the `:warn/publish-pr` calls). The event stream cannot carry those.
- The helpers that print take no logger, so the change would also mean threading one through.

### `capsule-runtime-spec-wiring`

- The spec names `dag_executor/protocols/impl/docker.clj`, which is gone. The OCI runtime adapter replaced it,
  under `protocols/impl/runtime/`.
- It asks for N11 §5.1's `:network-policy` with `:deny-all` and `:allow-all`, and for secrets injected as
  `-e NAME=VALUE`. N11-delta-2 (egress control) amends both. Its §11 replaces `:network-policy` with a profile
  (`:none`, `:restricted`, `:standard`, `:full`), and its §1 refuses `:full` in governed mode. Its §5.1 lets a
  credential reach the capsule only as an opaque token, with the value kept in the sidecar.
- The execution plan already carries `:network-profile` and `:secrets-refs`, and `build-security-args` in
  `runtime/oci_cli/container.clj` applies `--network=none` for `:none` and `:restricted`. Wiring the profile from
  operator configuration (N11-delta-2 §1 item 5) is work for that delta, not for this spec.

## Changes in Detail

| File | Change |
|------|--------|
| `work/archive/stale/migrate-runner-println-to-structured-logging.spec.edn` | Moved from `work/`, unchanged. |
| `work/archive/stale/capsule-runtime-spec-wiring.spec.edn` | Moved from `work/`, unchanged. |
| `work/QUEUE.md` | Regenerated. It also drops `observe-own-prs` and `doctor-git-option-and-ripgrep`, which #3675 and #3677 moved to `work/done/` without regenerating it. |

`docs/progress-review-2026-04-13.md` still names both specs. It is a dated review, so it stays as written.

## Testing Plan

- `git grep` finds no `:blocked-by` or other spec that names either one.
- `bb work:queue` lists 93 specs. markdownlint is clean on `work/QUEUE.md` and this file.

## Deployment Plan

Nothing to deploy. Only files under `work/` and this document change.

## Related Issues/PRs

- #519 moved the runner's `println` calls out of `runner.clj`.
- `specs/normative/N11-delta-2-egress-control.md` amends N11 §5.1.

## Checklist

- [x] Every claim above checked against main
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
