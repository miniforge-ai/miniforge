<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Exercise fictional orders through a separate application

## Overview

Provide the local orders sample with a database and a loopback API.
Keep this example outside all default projects.

## Motivation

Readiness needs a fresh application response after seeding.
A controller that reads its own seed receipt cannot establish the result of a database join.

## Changes in Detail

The API surface class 2 example accepts bounded JSON from a trusted local driver.
Both services check the environment credential. SQLite enforces the customer relationship.
A failed seed rolls back the entire transaction. Payment and reset require the current revision.

## Testing Plan

Run pytest, Ruff and strict mypy. Exercise the application over private sockets from
the Sandbox resolver and verifier with empty, static and generated rows.
Keep provider qualification separate.

## Deployment Plan

Use the reviewed fixture only inside an isolated local test target.
Give each environment private scratch storage, a new credential and a pinned image.
Require a trusted driver. Disable public access and preview.
Stop new placements on rollback and retain outstanding cleanup records.

## Related Issues/PRs

- [Orders scenario](https://github.com/miniforge-ai/miniforge/issues/3166)
- [Service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Local plan](https://github.com/miniforge-ai/miniforge/pull/3573)

## Checklist

- [x] Exercise a real SQLite transaction and independent read.
- [x] Keep credentials and production data out of the fixture.
