<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# Check delegated Sandbox inspection

Run `bb test:sandbox-inspection` from the repository root with the
usual JVM test prerequisites. Use the shared JVM scheduler on shared
machines. The task runs local synthetic cases and exits unsuccessfully
if a suite fails, is missing or has no passing assertions. It requires
no provider, credentials or running host.

## What the command verifies

| Area | Checks |
| --- | --- |
| Sessions | Operator restart, recipient identity, replacement sessions and distinct controllers |
| Delegation | Parent withdrawal, approval conflicts, policy changes and the shortest deadline |
| Environment | Both principals may read the same object. A different tenant, project, run, holder, provider identity or generation stops delivery. |
| Transport | Current authority under the service lock, exceptions, interruption, timeout handling and release of the lock |
| Disclosure | Both representations of the successful result match the expected public view. Withdrawal suppresses the response and a fresh connection receives zero bytes. |

The delegation and approval suites exercise admission separately.
The MCP tests use an in-memory authority source. A green run cannot
establish the provenance of a deployment's records or its I/O deadlines.

## Exercise an embedding host

Use the [inspection probe](../../projects/sandbox/test/ai/miniforge/sandbox/inspection_probe.clj)
on the Sandbox integration test classpath. Supply the host's actual
inspection ports and a fresh, disposable authorized fixture per case.
The fixture owns cleanup and a bounded execution deadline.

```clojure
(is (true? (probe/check! ports scope expected-public-view invalidate!)))
```

Derive the public view independently of the client. The probe requires
a successful control read. On the next stream it calls `invalidate!`
after the client returns a read, before the transport writes the result.
Change one authoritative record synchronously under the shared fence.
Return true only when the change took effect. Never wait for another
thread to acquire that lock. Leave the change in place through reconnect.

Run separate cases for each session, controller conflict, parent grant,
stop state, expiry, deployment policy, data policy, relationship and live
lease. Exercise missing authority too. Every permission lookup must return an
explicit allow or deny. A no-op, failed mutation, lookup exception or
indeterminate permission cannot establish a successful denial.

## Review the differences for the selected host

Have an agent trace the actual session, approval, delegation, policy
and lease lookups to their sources at the selected revision. Verify
that all relevant writers share the delivery fence. Run the cases
above and exercise real read and write deadlines. Record the host
revision, results and exceptions without private fields. Keep the
activation decision separate from these tests.
