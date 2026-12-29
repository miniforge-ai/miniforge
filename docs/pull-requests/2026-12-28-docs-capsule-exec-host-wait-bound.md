<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(dag-executor): say how long after its deadline a capsule command's call can return

## Overview

At a capsule command's deadline the supervisor sends it TERM, and KILL
`stop-grace-seconds` later, so a command that ignores TERM runs until
then. The host's call that runs it can return later still. The
docstrings said only
that the host bounds the runtime CLI "a little later". This PR states the
bound once, in `env-deadline/host-grace-ms`, in terms of the constants
that set it, and points the other docstrings there. It changes no code.

## Motivation

The trace of a command still running at its deadline, on the container
(`exec-in-container`) and Kubernetes (`exec-in-pod`) paths:

1. The host closes the runtime CLI's stdin at the deadline. The
   supervisor in the capsule then sends TERM to the command's process
   group, waits `stop-grace-seconds` (2), sends KILL and exits with the
   timeout code. A runtime CLI that passes that exit on returns within
   about 2 s of the deadline.
2. The host's own bound on the CLI is the command's budget plus
   `host-grace-ms` (10000). A CLI that does not exit is stopped there, and
   `destroy-process-tree!` can take up to twice `graceful-shutdown-ms`
   (1000) more, so the call returns about 12 s after the deadline.
3. On such a runtime the capsule's release, which has its own bounds,
   comes after and sets when the run ends.

Of the docstrings, only `host-grace-ms` states these figures, so a
change to a constant leaves no other docstring stale.

## Changes in Detail

1. `environment-deadline/host-grace-ms`: the two bounds above, in terms
   of `stop-grace-seconds` and `process/graceful-shutdown-ms`, and that
   release then sets when the run ends.
2. `environment-deadline/host-timeout-ms`: the host's wait can end after
   the command's deadline, with a pointer to `host-grace-ms`.
3. `oci-cli.container/exec-in-container`: "The host bounds the CLI a
   little later" now says the call can return after the command's
   deadline and points to `env-deadline/host-grace-ms`. The supervisor
   now "begins stopping" the command at the deadline, where it said it
   stops it then.
4. `kubernetes-exec/host-ms`: the host's bound on `kubectl exec` ends
   `env-deadline/host-grace-ms` after the command's deadline. The
   namespace docstring is left as it is; an open PR rewrites it.
5. The `execute!` protocol docstring's `:timeout-ms` entry: a container
   executor's call can return after it.
6. verify's `bounded-test-timeout` and `unless-run-ended`: the tests'
   termination begins at the cut timeout. On the host `run-tests!` kills
   their process tree then. In a capsule the supervisor sends TERM at the
   deadline and KILL `stop-grace-seconds` later, so tests that ignore
   TERM run until then, and the call can return later still.

## Testing Plan

1. The diff changes docstrings and this document only: every changed
   Clojure line is inside a docstring. Each changed file's forms, read
   with every string blanked, equal those on main.
2. clj-kondo and `bb fmt:clj:check` on the changed files: clean.
3. `bb pr-budget`: 42 of 600. Docstring lines count as reportable;
   blank lines, comment lines and generated paths do not.

## Deployment Plan

None.

## Related Issues/PRs

1. #3332, #3328, #3338 and #3339 (merged): a governed run's deadline and
   `mf run --max-time`.
2. N11 §2.2.

## Checklist

1. No code change.
2. Of the docstrings, only `host-grace-ms` states the bounds.
3. Every other changed docstring points to `host-grace-ms` by name.
