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
   4. `:provider-env`: the seven capsule variables that take Claude Code off the gateway, read from the
      provider selection of the sha256-verified 2.1.332 linux-arm64-musl build, the task image's pin:
      `CLAUDE_CODE_USE_BEDROCK`, `_VERTEX`, `_FOUNDRY`, `_ANTHROPIC_AWS`, `_ANTHROPIC_GOOGLE_CLOUD` and `_MANTLE`
      pick a cloud provider and ignore `ANTHROPIC_BASE_URL`; `CLAUDE_CODE_USE_GATEWAY` picks a cloud-gateway mode
      with its own sign-in. The executor refuses a gateway launch whose capsule env sets one (#3331).
   5. A comment block describing the field, with the rule that every `HEAD` route is `:local` and every
      `:local` response is `204` (N11-delta-2 §5.8.1, §5.8.7 item 7).
2. `components/llm/test/ai/miniforge/llm/backend_gateway_test.clj`: the credential is one `:claude` reads,
   the base-URL variable is the backend's own override, the upstream is `https`, header names are lower case,
   the routes are exactly the three declared ones, including the local `204`, the event is the declared data,
   the `:provider-env` list is exactly the seven variables with none a credential or capsule variable, every
   backend's `HEAD` routes are `:local` and its `:local` responses `204`, and `:codex` declares none. Test names
   follow `testing/standards.mdc`: `test-<behavior>`.
3. N11-delta-2 Annex A, now that the spec is on main (#3315): the model gateway bullet records the `:claude`
   backend's `:gateway` map, and the backend data bullet says that map declares auth header names and an
   upstream, while no backend declares §5.2's credential hosts.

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
