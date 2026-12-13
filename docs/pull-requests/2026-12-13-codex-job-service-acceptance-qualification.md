<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(job-service): qualify acceptance history across an audit outage

## Overview

Part of #2508. Use signed loopback requests, the in-process runner, and a
disposable file ledger to follow a fictional job through application acceptance.

## Changes in Detail

- Deny another principal in the same tenant, a principal in another tenant,
  a stale policy revision, and a caller-supplied acceptance flag.
- Simulate loss of audit write readiness just after the application's exact
  receipt is issued. Preserve the validated job and its queued intent.
- Reopen the listener and file ledger. Resume from the prior cursor, verify
  one effect for the original control, and check the ordered history after
  trusted delivery and publication. Compare the execution, domain, and delivery
  states independently.

## Testing Plan

Run from `projects/job-service` with Temurin 21.0.6, Clojure 1.12.0 and HTTP Kit
2.9.0. The project integration job runs this namespace in CI.

```sh
clojure -M:integration -e "
(require 'ai.miniforge.job-service.acceptance-http-integration-test)
(let [{:keys [fail error]}
      (clojure.test/run-tests 'ai.miniforge.job-service.acceptance-http-integration-test)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
"
shasum -a 256 deps.edn test/ai/miniforge/job_service/{http_fixture,acceptance_http_fixture,acceptance_http_integration_test}.clj
```

| File | SHA-256 |
| --- | --- |
| Acceptance fixture | `715e55f0f0bb0e73a0fde06c107c327168fbf7e48f059f3e6aeaa2c1b94fbc70` |
| Acceptance integration test | `7445e927c1d0a6ac26eb8fa3fafa3a3a02e5c0424578ef2b9ea9851001b57936` |

## Deployment Plan

The test uses a synthetic application authority and toggles the audit write
probe. Both authority and transport are local fixtures.
