<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-config): a connector ref has the same id in every process

## Layer

`pipeline-config`: how `instantiate-connectors` names the connectors it creates.

## Overview

A pipeline's environment names its connectors by refs such as `:conn/in`. Binding replaces each ref with a UUID. That
UUID is now derived from the ref. It was random.

## Motivation

Preparation for #2424. A stage can spawn others, and a spawned stage inherits its parent's connector. A run that goes on
in another process reads the spawned stages from disk. With a random id, the connector that they name would not exist
there.

## Changes in Detail

1. `instantiate-connectors` gives each ref the name-based UUID of its printed form, as `pipeline-plan` does for stage ids.
2. The ids are only unique within one environment. Each run has its own map of connectors, so nothing compares ids of
   two environments.
3. The cursor store's docs said that stage and connector ids change on every run. They now say what each id depends on.
   The store still keys cursors by stage name and schema name.
4. The commit hook adds stratum metadata to `connector_registry.clj`, and the file gets its copyright header.

## Testing Plan

`connector-refs-are-the-same-every-time-test` instantiates the same two refs twice and compares their ids. It also
checks that two refs of one connector type still get two connectors.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2424 (tracker #2421).

## Checklist

- [x] Test added.
- [x] Docs that described the old ids corrected.
