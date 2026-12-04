<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): a timed-out capture call reports the timeout

## Overview

When a non-streaming CLI call (`default-exec-fn`) passed its timeout,
`stop-capture-process!` killed the process tree, waited again to reap
it, and returned the exit status of that second wait. The killed CLI's
status says nothing about the call, and it can be 0, so a timed-out call
could come back as a success. The timeout branch now keeps the timeout
result, `{:exit -1 :err "Process timed out"}`, after reaping, as the
cancellation branch above it already does.

## Motivation

`destroy-process-tree!` kills the descendants first, then the CLI. A
process that waits on its children can see them die and exit on its own
before its own kill lands. A POSIX shell's bare `wait` returns 0 once its
children are gone:

```text
$ (sh -c 'sleep 600 & echo $! > wpid; wait'; echo "sh exit=$?") &
$ kill -9 "$(cat wpid)"
sh exit=0
```

`capture-process-cleanup-test/timeout-kills-capture-process-tree-test`
runs that fake CLI and asserts "the timed-out call reports a failed
exit". It failed once in the Linux dogfood loop, with exit 0, while a
dogfood run was loading the machine; it passed when rerun alone. That
matches the race above: under load, the shell can run between the two
kills.

The product effect is in `complete-impl`. With exit 0,
`parse-cli-output` takes the success branch: blank stdout becomes an
"empty_success_output" error that does not say the call timed out, and
any stdout the CLI wrote before it was killed comes back as a successful
answer. With a nonzero kill status (137), the call failed but its error
carried only stderr, so nothing said it had timed out either.

The streaming path already reports a timeout whatever the killed
process exits with (`stream-exec` keeps its `timeout-result`).

## Changes in Detail

1. `stop-capture-process!`: on timeout, destroy the tree, wait
   `post-kill-join-timeout-ms` to reap it, and return the timeout result
   instead of the second wait's. The docstring states that the result is
   the timeout whatever the killed process exited with.

## Testing Plan

1. `interface-test/stop-capture-process-waits-after-destroy-test` drives
   `stop-capture-process!` with a first wait that times out and a second
   wait that returns exit 0. It asserted that the call returned exit 0
   and empty stderr, which pinned the race's outcome as the contract. It
   now asserts exit -1 and "Process timed out" and still checks the
   destroy and both waits (`[5 7]`). The new assertions fail on main
   (2 failures).
2. `capture-process-cleanup-test` passes, including the real-process
   timeout test, which no longer depends on which of the two kills the
   shell sees first.
3. All 26 llm test namespaces on the workspace dev classpath: 289 tests,
   1660 assertions, 0 failures.

## Deployment Plan

No migration. A timed-out capture call's error now carries "Process
timed out" as its stderr instead of the CLI's own stderr, as a cancelled
call's does.

## Related Issues/PRs

Found by the Linux dogfood loop (a one-off failure of
`timeout-kills-capture-process-tree-test` under load).

## Notes

1. Not changed: the cancelled branch, and the interrupt and error paths,
   which already kept their own outcome.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
- [ ] Copilot threads answered and resolved, CI green
- [ ] Merged
