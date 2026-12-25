<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): validate backends.edn against a schema as it loads

## Overview

`llm/backends.edn` now has a Malli schema, checked when the file loads. A file the schema refuses fails the load
with an `:anomalies/incorrect` anomaly. The anomaly names the path of the refused value, such as
`[:claude :gateway :upstream]`, in its message and under `:backends/path`. The schema closes each backend's
`:gateway` map (N11-delta-2 §5.8.1), so a misspelled or unknown gateway field fails the load. A backend's other
fields stay open.

## Motivation

Rule 007 (config-as-data) requires a schema for every EDN config file, validated at load, with an error that
names the offending key. backends.edn had none. #3311 added the `:gateway` map, which the model gateway reads. A
wrong value there would otherwise show up only when a governed launch builds the gateway, or as a request the
gateway refuses.

## Changes in Detail

1. `llm-client/backend-schema`, new:
   1. `EnvName` and `HeaderName`: a variable name in upper case, and a header name in lower case, as the gateway's
      server reports it.
   2. `Route`: a closed map of `:method`, `:path` and an optional `:local {:status 204}`. Every HEAD route must
      be `:local`, which `test-every-head-route-is-local-and-every-local-answer-is-a-204` already required of the
      data.
   3. `Gateway`: the closed `:gateway` map with every §5.8.1 field required. The `:upstream` is `https://` and a
      host, with no path.
   4. `invalid-path`: the path of the first refused value in the whole file, or nil. The file is a map of backend
      keywords to backend maps, each with an optional `Gateway`.
2. `llm-client/settings`: `load-backend-data` validates the data it reads and throws the anomaly with the path.
   It already threw an `:anomalies/not-found` anomaly for a missing file. Both run when the namespace loads, so a
   bad file fails at startup and never mid-run.
3. The message `:backends.system/invalid` in the llm catalog.

`:drain-ms` is not in the schema yet. It reaches backends.edn with #3376, the gateway drain PR stacked on #3348,
which adds its schema entry, with its default, if this PR lands first.

## Testing Plan

1. JVM tests:
   1. The shipped backends.edn is valid.
   2. Each refused value is named by its path: a missing field, an `http://` upstream, an unknown field, an
      upper-case header name, a HEAD route that is not local, a local answer other than 204, a provider selector
      that is not a variable name, and a backend key that is not a keyword.
   3. Loading a file with an `http://` upstream throws `:anomalies/incorrect` with `:backends/path`
      `[:claude :gateway :upstream]` and the path in its message. The test redefines `io/resource` for
      `llm/backends.edn` only, so the llm message catalog, a delay that loads through `io/resource`, still loads
      its own file whichever test forces it first.
   4. The existing gateway declaration tests and the llm interface tests pass.
2. Mutants, each failing the tests: no check at load, an open `:gateway` map, no HEAD check, and an upstream
   regex that allows `http://`.

## Deployment Plan

No change for a valid file. An installation with an edited backends.edn that the schema refuses now fails at
startup and names the value.

## Related Issues/PRs

1. #3311: the `:claude` backend's `:gateway` map, which this schema covers.
2. #3376, the gateway drain PR, stacked on #3348, which adds `:drain-ms` and its schema entry.
3. N11-delta-2 §5.8.1: the declaration's fields.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered
