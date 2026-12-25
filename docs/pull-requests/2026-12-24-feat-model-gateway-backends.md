<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): declare the Claude backend's model gateway

## Overview

Adds a `:gateway` map to the `:claude` entry in `backends.edn`, as N11-delta-2 §5.8.1 specifies. It names the
credential the gateway holds, the capsule variables for the token and the gateway's URL, the upstream, the
client, credential and auth headers, the routes the gateway accepts, and the event that ends a stream the
upstream cut. Data only, with a test of its shape.

## Motivation

The model gateway and the OCI executor read the backend's gateway contract as data, so neither holds
backend-specific code. `:codex` gets no declaration, so a governed Codex launch fails closed until its CLI's
base-URL handling is checked.

## Changes in Detail

1. `components/llm/resources/llm/backends.edn`:
   1. `:claude :gateway`: `ANTHROPIC_API_KEY` held by the gateway; `ANTHROPIC_AUTH_TOKEN` and
      `ANTHROPIC_BASE_URL` in the capsule; upstream `https://api.anthropic.com`; client header `authorization`
      with scheme `Bearer`; credential header `x-api-key`; auth headers `authorization` and `x-api-key`.
   2. Routes: `POST /v1/messages`, `POST /v1/messages/count_tokens`, and `HEAD /api/hello`, which the
      gateway answers itself with `204`.
   3. `:stream-interrupted`: Anthropic's streaming error event as data, `{:event "error" :data {:type "error"
      :error {:type "api_error"}}}`. The gateway puts its catalog text at `[:data :error :message]`, serializes
      `:data` as JSON, and writes the frame itself, with the two leading newlines that end an event the cut left
      open. No catalog text can break the JSON or the SSE framing.
   4. A comment block describing the field.
2. `components/llm/test/ai/miniforge/llm/backend_gateway_test.clj`: the credential is one `:claude` reads,
   the base-URL variable is the backend's own override, the upstream is `https`, header names are lower case,
   the routes are exactly the three declared ones, including the local `204`, the event is the declared data,
   and `:codex` declares none. Test names follow `testing/standards.mdc`: `test-<behavior>`.

## Testing Plan

1. The new test passes on the JVM.

## Deployment Plan

No runtime change: the executor reads the declaration in a later PR.

## Related Issues/PRs

1. N11-delta-2 §5.8 spec PR #3315 (docs/n11-delta-model-gateway). Merge it first: this PR implements §5.8.1,
   which is not on main until #3315 merges.
2. The model-gateway component PRs (feat/model-gateway-core and the server PR stacked on it).

## Checklist

- [x] Apache header on the new Clojure source
- [x] Test under 100 ms, in the component
- [ ] Every Copilot finding fixed or answered
