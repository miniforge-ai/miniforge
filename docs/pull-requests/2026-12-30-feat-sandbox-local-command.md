<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Run the local operator command

## Overview

Run one mfs invocation from the Sandbox project. The class 2 command
uses class 1 installation settings and the existing client protocol.

## Motivation

Operators need a fixed destination and identity for each request.
Command arguments and repository files must never select the proof file.

## Changes in Detail

Read a single flat UTF-8 EDN map from the operator's private installation.
Bind target, tenant, principal and isolation profile before negotiating.
The service still checks fresh authorization. Print one JSON response
and return its exit code. Leave the default mf command unchanged.

## Testing Plan

Exercise help and version before installation. Refuse a missing service,
malformed IDs, redirects, trailing forms, unsafe file modes and oversized
input. Negotiate capabilities through a real private socket. Check output
for the enrolled target and absence of the operator proof.

## Deployment Plan

From `projects/sandbox`, run `clojure -M:mfs --version` or
`clojure -M:mfs --help`. The version identifies a development build.
For `clojure -M:mfs capabilities`, use an enrolled local installation.
Protect `~/.miniforge-sandbox` with mode 0700 and restrict ancestor
permissions and ACLs. Keep the installation stable during requests.
The directory contains `service.sock`, the private `operator.key` and
`local.edn` with mode 0600 or 0400. Limit the settings to 8192 bytes.
Replace these examples with values from the trusted enrollment.

```edn
{:schema 1 :caller "operator" :target "local" :created-ms 1700000000000
 :tenant "3110a522-b985-412e-99d5-85d274707ac3" :tenant-name "Example"
 :operator "19738165-3369-463d-83aa-686a241f1d2e" :operator-name "Example"
 :target-name "Development" :profile :isolation/shared-kernel
 :limit 8192 :timeout-ms 3000}
```

Quote display names as EDN strings. Escape embedded quotes and backslashes.
Keep the byte limit at most 8 MiB and the deadline at most 30 seconds.
The command neither enrolls an operator nor starts a service.
To roll back, stop invoking this build and preserve the installation
and operation references. Reconcile pending operations before retrying.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Standalone package](https://github.com/miniforge-ai/miniforge/issues/3170)

## Checklist

- [x] Keep help and version available before enrollment.
- [x] Pin the service and credential paths.
- [x] Exercise local negotiation without disclosing credentials.
