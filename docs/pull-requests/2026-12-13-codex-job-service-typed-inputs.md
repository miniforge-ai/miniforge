<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-service): validate inputs for published workflows

## Overview

Part of #2508. Deployments can declare a typed input object for a specific
published workflow and version.

## Motivation

Clients can discover the allowed inputs before submission. The service
enforces the same shape before it saves admission or queues work.

## Changes in Detail

- Compile trusted Malli object schemas during service construction and
  generate the corresponding workflow discovery document.
- Refuse invalid declarations or submitted inputs. Existing catalog entries
  without a declaration continue to accept JSON objects.

## Testing Plan

Run the job-service tests. Check discovery, successful validation,
malformed declarations and rejected inputs with no admission or worker launch.

## Deployment Plan

Provide `input-shapes` keyed by published workflow references. Declare JSON
object properties with string keys so validation uses the same spelling as
the client.

Use JSON objects, arrays, tuples, strings, string enums, booleans,
integers and numbers. String patterns use an anchored ASCII regular-expression
subset with at most one quantifier on a literal or positive character class. Startup rejects local registries,
references, UUID values
and discovery overrides. A UUID input can be declared as a string.
