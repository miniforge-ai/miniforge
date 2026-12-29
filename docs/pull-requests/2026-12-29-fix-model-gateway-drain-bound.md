<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(model-gateway): bound a gateway's drain time

## Overview

A backend's `:gateway` declaration may set `:drain-ms`, and the gateway program takes it from its config. Neither
side had an upper bound. This PR sets one, Integer/MAX_VALUE milliseconds, defined once in `model-gateway` and
checked by the gateway at its start and by the executor before it builds anything.

## Motivation

`backend_schema` accepts any positive integer as `:drain-ms`, and stays as it is. The gateway's drain multiplies
it into nanoseconds (`http/server.clj`), which overflows a long above about 9.2e12 ms, and the sidecar's stop grace
in whole seconds (`stop-grace-s`) is passed to the runtime's `stop`. A bound of Integer/MAX_VALUE ms, about 24.8 days,
keeps both in range. It is a
technical ceiling, not a product setting.

## Changes in Detail

1. `model-gateway/limits` (new, in `program-files`): `max-drain-ms`, Integer/MAX_VALUE as a long.
2. `model-gateway/interface`: re-exports `max-drain-ms` for the host, and lists `limits.clj` in `program-files`.
3. `model-gateway/main`: `config-problem` gives `:drain-ms-invalid` unless `:drain-ms` is an integer from 1 to
   `max-drain-ms`. The `:drain-ms-invalid` text names the range, with the bound as `{max}`.
4. `oci-cli/gateway`: `resolve-gateway` refuses a declared `:drain-ms` that is not an integer from 1 to
   `max-drain-ms` with `:egress/gateway-drain-invalid` and `:gateway/drain-invalid`, first, before the credential
   checks and before anything is created. The message names the backend, the declared value and the bound.
5. N11-delta-2: §5.8.1's declaration table and refusals, §5.8.4 item 4, and Annex A's model gateway entry give the
   bound.

6. `projects/data-foundry`, `projects/miniforge-core` and `projects/miniforge-tui` list `model-gateway`: their
   `dag-executor` now requires its interface. The lines are the ones #3575 adds.
7. `components/dag-executor/deps.edn` lists `model-gateway`, which `oci-cli/gateway` now requires, so the component
   loads through its own declared dependencies. The line is the one #3575 adds. `llm` is unchanged.

## Testing Plan

1. Component tests, run through the JVM scheduler: the 7 model-gateway namespaces and 5 gateway namespaces of
   dag-executor, 143 tests and 1854 assertions, 0 failures and 0 errors.
2. New rows:
   1. `main-test`: `config-problem` gives nil at `max-drain-ms`, and `:drain-ms-invalid` at one past it and at
      Long/MAX_VALUE. The `:drain-ms-invalid` text names "from 1 to 2147483647".
   2. `gateway-test`: `resolve-gateway` keeps a declared `:drain-ms` at the bound, and refuses one past it and
      Long/MAX_VALUE with `:egress/gateway-drain-invalid`, naming the backend and the bound and not the value.
   3. `gateway-test`: `stop-grace-s` of the bound is 2147485 seconds, within a 32-bit count.
   4. `interface-test`'s existing check that the program's files require only each other and babashka covers
      `limits.clj`.
3. Each mutant, loaded in memory and restored, fails its rows:
   1. `config-problem` without the upper bound: 2 failures in `main-test`.
   2. `resolve-gateway` without the upper bound: 2 failures and 4 errors in `gateway-test`.
   3. After restoring: 22 tests, 0 failures.
4. Project tests: `main_process_integration_test`, which runs the program under bb from `program-files`, and
   `gateway_config_integration_test`: 2 tests, 12 assertions, 0 failures.
5. Lint on every changed file: cljfmt, clj-kondo with 0 errors and 0 warnings, stratum lint with no rewrite, and
   markdownlint.
6. From `components/dag-executor`, `clojure -M` requiring `oci-cli.gateway` through the component's own deps.edn
   fails without change 7, unable to locate `ai/miniforge/model_gateway/interface`, and loads with it.

## Deployment Plan

No backend declares a `:drain-ms` near the bound: `:claude` declares 5000. No run changes on merge.

## Related Issues/PRs

1. #3376, the drain, whose stop grace this bound keeps a 32-bit count of seconds.
2. #3676, the gateway's lifetime, whose sum still saturates for a drain past the bound, which `resolve-gateway`
   now refuses before the sum is taken.

## Checklist

1. [x] Apache header on the new Clojure source.
2. [x] Messages through the catalogs.
3. [x] Anomalies returned as data.
4. [x] Test descriptions in "given … → …" form.
5. [x] One definition of the bound.
6. [ ] CI green.
7. [ ] Copilot review addressed.
