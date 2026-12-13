<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(job-service): exercise the fictional client over signed HTTP

## Overview

Part of #2508. Run the published Python example against the real listener
with a synthetic identity and a temporary file-backed ledger.

## Motivation

The example and service each have separate tests. This check exercises
their wire compatibility with real sockets and restarts the service
between calls.

## Changes in Detail

Submit and inspect in the first service, then retry the same body and key
after reopening the ledger. Confirm one worker invocation, one stable ID
and a 409 for a changed body.

## Testing Plan

With Python 3.10+ and a POSIX filesystem, run from `projects/job-service`.

```sh
clojure -M:integration -e "
(require 'ai.miniforge.job-service.thin-client-integration-test)
(let [{:keys [fail error]}
      (clojure.test/run-tests 'ai.miniforge.job-service.thin-client-integration-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
"
```

## Deployment Plan

The fixture uses loopback, synthetic keys and a temporary ledger.

## Dependencies

- #2888 supplies the hosted composition and loopback fixture.
