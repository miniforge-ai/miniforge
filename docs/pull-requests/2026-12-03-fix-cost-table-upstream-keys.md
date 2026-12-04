<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): price each model from its own upstream entry; keep curated keys

## Overview

The weekly cost-table refresh would have written wrong prices, and it
dropped hand-curated keys. This PR fixes the mapping and the refresh
script, refreshes the table, and runs the script's tests in the workflow.

The workflow's other failure is not fixed here. It cannot open its PR
because its GitHub App token step fails; see Deployment Plan.

## Motivation

Issue 2352 tracks the refresh workflow failing every week since November.
The last run's log shows two separate problems.

1. The token step fails with `Not Found` for the repository installation.
   The workflow uses the `miniforge-release-updater` app. That app is not
   installed on this repository, and it has `contents: write` only, with
   no pull request permission.
2. The changes it tried to propose were wrong. The mapping priced six GPT
   models from a sibling's entry. For example, `gpt-5.2` was priced as
   `gpt-5-mini` ($0.25 / $2.00), but upstream lists `gpt-5.2` at
   $1.75 / $14.00. Four Claude ids were unmatched, because upstream dropped
   the old Anthropic-API keys they mapped to.

The refresh also rebuilt each entry from its two prices, so it dropped
`gemini-2.5-pro`'s `:max-input-tokens 200000` cutoff. Float noise from
per-token prices made unchanged prices show up as changes.

## Changes in Detail

1. `cost-source-mapping.edn`: upstream now prices every GPT-5 and current
   Claude id under the same key, so those entries are gone. The retired
   `claude-opus-4` and `claude-sonnet-4` map to Bedrock's base-region keys,
   which keep the same list price. `claude-haiku` still maps to
   `claude-haiku-4-5`.
2. `refresh-cost-table.bb`:
   - A matched entry takes upstream's two prices and keeps every other key.
     Only a price difference counts as a change. The change summary
     reports the entry as written, curated keys included.
   - Per-1M prices are rounded to six places, which removes float noise.
   - Upstream marks a long-context price as
     `input_cost_per_token_above_<N>k_tokens`. The refresh sets
     `:max-input-tokens` to the smallest such N thousand. Past that cap the
     estimate is unknown instead of a base-rate figure. This caps gpt-5.4
     and gpt-5.4-pro at 272,000, and claude-sonnet-4 at 200,000. It matches
     gemini-2.5-pro's existing 200,000.
   - The writer emits an entry's other keys after the prices. It prints
     whole-cent prices with two decimals and finer prices in full, instead
     of rounding them to cents. The output does not depend on the locale.
3. `cost-table.edn`: refreshed from litellm commit `adff6fb33c4b`. The
   comments inside the map moved to the header, because a refresh rewrites
   the map body.
4. The workflow runs `scripts/refresh-cost-table-test.bb` before the ETL.
   No other job ran it.

Price changes (per 1M tokens, input / output):

| Model | Before | After |
| --- | --- | --- |
| gpt-5.4 | 5.00 / 25.00 | 2.50 / 15.00 |
| gpt-5.4-pro | 15.00 / 75.00 | 30.00 / 180.00 |
| gpt-5.3-codex | 5.00 / 25.00 | 1.75 / 14.00 |
| gpt-5.2-codex | 3.00 / 15.00 | 1.75 / 14.00 |
| gpt-5.2 | 3.00 / 15.00 | 1.75 / 14.00 |
| gpt-5.1-codex-max | 3.00 / 15.00 | 1.25 / 10.00 |
| claude-haiku | 0.25 / 1.25 | 1.00 / 5.00 |

New `:max-input-tokens` caps: gpt-5.4 and gpt-5.4-pro at 272,000, and
claude-sonnet-4 at 200,000.

## Testing Plan

1. `bb scripts/refresh-cost-table-test.bb`: 17 tests, 33 assertions,
   0 failures. New tests cover curated keys kept, float noise, sub-cent prices, and writes that read back to the same data.
   They also cover tier caps and a change summary that matches the written entry.
2. Mutation checks: writing the fresh prices without merging fails the
   curated-keys test. Removing the rounding fails the float-noise test.
   Dropping the tier cap fails the tier test. Reporting only the fresh
   prices as `:after` fails the summary test.
3. `bb scripts/refresh-cost-table.bb` against live upstream: 7 prices
   updated, 3 caps added, 0 unmatched. A second run reports 0 updated.
4. `cost-test`, `cost-estimate-test`, `unknown-cost-test` under the shared
   JVM lock: 12 tests, 44 assertions, 0 failures.

## Deployment Plan

No code deploy step. The token failure needs an org admin. The app that
mints the token needs `pull_requests: write` and `contents: write`, and
it must be installed on this repository. One option is to grant that
permission to `miniforge-release-updater` and add this repository to
its installation. The workflow already uses its secrets. The
`bump-standards` workflow uses the same app for the same purpose.

Until then, a week with no upstream price change passes, because the
token step only runs when the table changed.

## Related Issues/PRs

Refs #2352.

## Checklist

- [x] Mapping uses each model's own upstream entry
- [x] Refresh keeps curated keys and ignores float noise
- [x] Table refreshed; second run is a no-op
- [x] Script tests run in the workflow
- [ ] App installation and permission (org admin)
