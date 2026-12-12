<!--
  Title: Miniforge.ai
  Author: Christopher Lester
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment): refuse expired claims and unavailable grant lookups

## Overview

Follow-up to #2838 for #2511. The controller checks request expiry again after provider preflight,
before accessing the ledger. This covers new claims, duplicate requests and reconciliation.
An exception from the grant authority becomes a receipted refusal without leaking the exception message.
Interrupts and fatal errors propagate.

## Layer

Environment admission and lifecycle.

## Testing

The agent-environment suite passed 224 tests and 945 assertions. An injected clock demonstrates expiry
during provider preflight for new and duplicate claims. The grant tests cover an authority exception, a fatal
error and the thread- and file-channel interruption variants.

## Known Limits

The admitted grant is rechecked by exec, copy and judge. Rechecking and revoking credentials during the
environment lifecycle remains separate follow-up work.
