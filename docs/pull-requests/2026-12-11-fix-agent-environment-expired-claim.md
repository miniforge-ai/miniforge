<!--
  Title: Miniforge.ai
  Author: Christopher Lester
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment): refuse expired claims and unavailable grant lookups

## Overview

Follow-up to #2838 for #2511. The claim checks request expiry again after provider preflight.
An exception from the grant authority becomes a receipted refusal without leaking the exception message.
Interrupts and fatal errors propagate.

## Layer

Environment admission and lifecycle.

## Testing

The agent-environment suite passed 223 tests and 941 assertions. An injected clock demonstrates expiry
during provider preflight, and the test checks that the ledger and provider stay empty. The grant tests cover
an authority exception, a fatal error and an interrupt.

## Known Limits

The admitted grant is rechecked by exec, copy and judge. Rechecking and revoking credentials during the
environment lifecycle remains separate follow-up work.
