<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(semantic-analyzer): the judge takes a file's component from its path

## Overview

The policy gate's LLM judge is now told how a Polylith workspace names its
components: a file belongs to the component or base its path names (the
directory after `components/` or `bases/`), and a deeper namespace segment
(`governance` in `ai.miniforge.event-stream.governance.schema`) or a keyword
prefix does not name a component. It must not tell the author to move code
or strings into a component or base that neither the file path nor the file
content names.

Both judge prompts (single-rule and batched) carry the same paragraph. The
change is that paragraph and a test that both system prompts carry it.

## Motivation

Dogfood run 57 (`n08-oci-governance`, base 60593c61a) failed 0/8 when its
first task hit "Exceeded 5 redirects". The denial that ended it was false.

The task added message keys for governance events to
`components/event-stream/resources/config/event-stream/messages/system.edn`.
The governance code is the namespace `ai.miniforge.event-stream.governance.*`
inside the event-stream component; there is no `components/governance`
(the one component with governance in its name, `governance-provenance`,
builds incident provenance dossiers and has no message catalog). The
localization standard (`standards/miniforge/foundations/localization.mdc`)
says message catalogs live under `resources/config/<component>/messages/`,
so the keys were where the rule puts them.

The judge reported `:std/localization` on that file twice:

1. Round 2: "move these keys to the governance component's own
   system.edn", beside two true localization findings. The agent did not
   act on it. Round 4 reworded two of the file's comments and two of its
   message strings without moving any key; policy-verify did not report
   the file in rounds 3, 4 or 5.
2. Round 6, the task's last allowed round: "these keys belong in the
   governance component's system.edn", the only policy finding. The round 6
   diff touched only `schema.clj` and its test; `system.edn` was the same
   as in round 5. The task failed on it, and its 7 dependents failed with
   it.

Of the workspace, the judge sees only the file's path and content, beside
the rule and its standard. It read "governance" in the namespace and the
message keys as the name of a component. Following
the finding would have meant creating a component the plan did not call
for.

## How this PR was made

1. Read the round 2 and round 6 policy-verify results and the task's
   commit bundle, and diffed `system.edn` across the six round commits.
2. Checked the workspace for a governance component or base (only the
   unrelated `governance-provenance`) and the localization standard for
   where catalogs belong.
3. Read the judge prompt templates: they give the rule, the standard, the
   file path and the file content, and say nothing about how components
   are named.
4. Added the paragraph to both system prompts and a test for it.

## Changes in Detail

1. `components/semantic-analyzer/resources/semantic_analyzer/judge-prompt.edn`:
   `:system` and `:batched-system` each gain one paragraph after the
   "report every violation" paragraph: a file's component is the directory
   its path names; a deeper namespace segment or a keyword prefix is not a
   component; do not direct a move into a component or base that neither
   the file path nor the file content names.
2. `components/semantic-analyzer/test/ai/miniforge/semantic_analyzer/prompts_test.clj`:
   a new `testing` block asserts both system prompts carry the paragraph.

## What this does not change

The judge can still flip its verdict on an unchanged file between rounds
(round 5 passed `system.edn`, round 6 failed the same content). Stable verdicts across rounds are a design change left
to the
operator. The `policy-calibration` component keeps its own judge prompt
and is not touched.

## Testing Plan

1. `ai.miniforge.semantic-analyzer` test namespaces (changed-files, core,
   judge, parsing, prompts, selection): 21 tests, 113 assertions, 0
   failures.
2. The next dogfood run's policy findings will show whether the judge
   still names components that do not exist.

## Deployment Plan

Merges to main. The next run built from main uses the new prompt. No
configuration change.

## Related Issues/PRs

1. #2766: the judge reports every place a rule is broken.
2. #2767: prompts require a source for any exemption claim.
3. #2697: the judge grades its findings; a minor one does not block.

## Checklist

1. [x] Tests added and passing.
2. [x] No change outside the judge prompt and its test.
3. [x] PR doc added.
