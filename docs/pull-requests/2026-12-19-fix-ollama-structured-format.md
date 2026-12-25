<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Pass response schemas to Ollama

## Overview and motivation

A caller that supplies a JSON schema expects the model to follow that
structure. The Ollama adapter omitted the schema from the chat request.

## Changes

Send a nonempty schema in the Ollama format field. Keep the system message,
temperature, context size and streaming flag. Leave the format unset when
the caller supplies no schema or an empty map.

## Testing plan

- [x] Inspect the request body at the HTTP boundary with a synthetic schema.
- [x] Verify the default request and explicit zero temperature.
- [x] Run the provider tests and replay two synthetic results downstream.

## Deployment and related changes

This builds on the adapter in #3177 and covers the structured output change
in #3185. The branch starts at the consumer's engine revision so it can
pick up the adapter fixes independently of other runtime changes.
