<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Sandbox observations from December 31, 2026 Pacific

The [local Orders trial](https://github.com/miniforge-ai/miniforge/issues/3167)
verified four checks in a disconnected Linux guest. The other 57 checks
in its inventory remain unrun. This is partial evidence for development.
It does not establish release readiness, transport parity or provider
qualification.

| Redacted report | Passed | Failed | Unrun | What the observer checked |
| --- | ---: | ---: | ---: | --- |
| [Synthetic](synthetic.edn) | 4 | 0 | 0 | Altered bindings, expiry during a probe, grant loss and uncertain withdrawal |
| [Real local](real-local.edn) | 4 | 0 | 57 | Placement, clone separation, reset and failed cleanup |

Each row describes one completed run. The inventories and revisions
differ. Do not combine the totals. Timestamps in both artifacts use UTC.

## What ran

The synthetic run used a file-backed controller, a fake provider and
four test cases with 48 assertions. The first observer load failed
before testing. The report covers the subsequent completed run.

The local run used a development build of the standalone client, a
local Unix socket and K3s. It exercised the fictional two-service
[Orders example](../../../../examples/sandbox-orders/README.md).
The integrated build combined work from
[#3803](https://github.com/miniforge-ai/miniforge/pull/3803),
[#3804](https://github.com/miniforge-ai/miniforge/pull/3804) and
[#3817](https://github.com/miniforge-ai/miniforge/pull/3817)
before final review. Its revision identifies the integrated file
inventory. Later changes to those branches require their own checks.
The trial used synthetic approval, simulated writer state and a
test adapter for fresh reads from the local cluster.

- The observer checked placement, runtime processes, storage and limits.
- The clone began with the original baseline on separate storage.
  Payment changed only the clone. The two credentials differed.
- A stale reset failed. An application read confirmed the prior state.
  A new approval restored the baseline and a repeated reset failed.
- After access withdrawal, the service retained outstanding cleanup
  while a runtime sandbox remained visible. Independent inventories
  for both allocations eventually showed zero trial objects, containers,
  runtime sandboxes and volumes.

The observer verified two signed action results and 1,369 controller
receipts. The trial used expiry for the clone and revocation for the
original. The complete withdrawal and residue controls require more
evidence. They remain unrun, as do checks involving the admin portal,
delegated agents and a clean installation.

## Earlier failures

Earlier attempts included a missed read deadline, a seed failure that
required manual teardown and a full receipt queue. The first packaged
trial reached reset but missed the deadline for retaining its evidence.
It cleaned up both allocations. An earlier observer summary incorrectly
marked that attempt complete. The corrected signed history retains the
failure and the original record.

The reported run overlapped independent runtime reads, retaining the
165-second limit and the same observation counts as the failed packaged
trial. Both actions verified within 136 seconds of clone activation.
This observation is specific to one run under changing load.

## How to check the artifacts

From this directory, run `shasum -a 256 -c reports.sha256` to detect
changes to the exact [N6](../../../../specs/normative/N6-delta-sandbox.md)
report bytes. Use a verified checkout. Keep each file unchanged,
including its original line ending. The checksum list alone cannot
establish the underlying observations.

Authorized reviewers need the protected inventory, original evidence
records and independent observation order to verify the real-local
report. The lifecycle verifier returns `:incomplete` for that report.
Private correlation records and signing keys remain outside Git.
