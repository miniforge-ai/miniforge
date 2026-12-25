<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(deps): every brick uses http-kit 2.9.0

## Overview

Six pins of http-kit 2.8.0 move to 2.9.0, the version two bricks already use. No source
changes.

## Motivation

1. http-kit 2.8.x has
   [four published security advisories](https://github.com/http-kit/http-kit/security/advisories),
   which 2.9.0 fixes. They cover request smuggling, response splitting, and the size
   limits of WebSocket messages and decompressed responses.
2. Two versions were in use. The root `:dev` and `:test` classpaths had 2.9.0, while the
   products that include `llm` had 2.8.0. Tests there ran against a version the products
   did not ship (#2921).

## Layer

Dependencies only.

## Changes in Detail

The version in `bb.edn` and in the `deps.edn` of `bases/cli`, `llm`, `web-dashboard`,
`webhook-intake` and `workflow`.

### What 2.9.0 changes, against our uses

1. `:tunnel? true` now returns an error. The network probe was its only user, and
   now opens its own tunnel instead (#3029).
2. A handler's own `Content-Length` and `Transfer-Encoding` are ignored. No handler here
   sets either.
3. Duplicate request headers join with a comma, not a newline. Nothing here splits them.
4. WebSocket upgrades need a standard handshake, and close codes 1016 to 2999 throw. The
   dashboard closes with no code of its own.
5. A client response of a few document types is a stream by default. The provider calls
   read JSON, which is still text.

### What this does not change

The CLI runs on Babashka, whose built-in http-kit it uses whatever these files say. The
CLI gets 2.9.0 when Babashka ships it. Babashka 1.12.217 does not.

## Testing Plan

1. Each of the seven projects that has http-kit now resolves 2.9.0 (`clojure -Spath`).
2. The tests of `llm`, `web-dashboard`, `webhook-intake`, the workflow's runner events and
   the CLI's web handlers pass on the JVM: 820 tests, 3777 assertions. They ran on the
   root classpath, which had 2.9.0 before this change too. CI's project runs are the first
   on the classpaths the products ship.

## Deployment Plan

Merge to main. Nothing to configure.

## Related Issues/PRs

1. #2921: the two versions, and the probe that needed the old one.
2. #2873: brought 2.9.0 to the two bricks that had it.
3. #3029: the probe opens its own tunnel, so it no longer needs 2.8.0.

## Checklist

- [x] Read the 2.9.0 release notes against every use of http-kit.
- [x] No source changes.
