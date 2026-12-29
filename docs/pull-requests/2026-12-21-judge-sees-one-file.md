<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(semantic-analyzer): the judge calls a public definition dead only when its file shows it

## Overview

The policy gate's LLM judge reads one changed file per call. It is now told
so: it does not see the rest of the workspace, a public definition the file
does not use may be used by a file it cannot see, and it must not report
such a definition as unused or dead code. It reports code as unused or dead
only when the file alone shows it: a private definition the file never
uses, code that can never run, or code left commented out.

Both judge prompts (single-rule and batched) carry the same paragraph. The
change is that paragraph and a test that both system prompts carry it.

## Motivation

A dogfood run of `n07-opsv-governed-actuation` (canonical workflow) lost a
verify round of 29.9 minutes and one of its five redirects to a false
`:std/no-dead-code` denial.

The task's new component `opsv-actuation` defined `ContentDigest` in
`schema.clj`. The judge, reading `schema.clj` alone, reported:

> ContentDigest is not referenced by any schema in this file (neither
> PrProposalInput nor ApplyProposalInput uses it), though its docstring
> claims it binds proposals to content hashes. Callers elsewhere in the
> workspace could not be checked from this file alone; wire it into a
> schema that needs it or delete it.

The same commit's `execution_schema.clj` used `schema/ContentDigest` four
times (`:pr/payload-hash`, `:pr/governance-hash`, `:apply/payload-hash`,
`:apply/governance-hash`). The definition was live. The judge said it could
not check other files and denied anyway. The agent moved the definition
into `execution_schema.clj` to clear the gate; the move was harmless but
was not needed.

`gate/policy_pack/judge.clj` runs one judge call per changed file
(`batched-semantic-analyzer`), and the prompt gives the judge the rule, its
standard, the file's path and the file's content. Nothing in the prompt
says the judge sees only that one file, so a definition used only by
another file looks unused.

## How this PR was made

1. Read the policy-verify result for the denied round and fetched the
   task's commit bundle.
2. Grepped the denied commit for `ContentDigest`: one definition in
   `schema.clj`, four uses in `execution_schema.clj`.
3. Read the judge wiring (`gate/policy_pack/judge.clj`, one call per file)
   and both judge prompt templates.
4. Checked every caller of the two prompts: `semantic-analyzer`'s
   `judge` namespace, reached only through the per-file
   `analyze-rule-on-files` and `analyze-rules-on-files`. No caller hands
   the judge more than one file.
5. Added the paragraph to both system prompts and a test for it.

## Changes in Detail

1. `components/semantic-analyzer/resources/semantic_analyzer/judge-prompt.edn`:
   `:system` and `:batched-system` each gain one paragraph after the
   component-naming paragraph: the judge sees one file; a public
   definition the file does not use may be used elsewhere and is not to be
   reported as unused or dead; report code as unused or dead only when the
   file alone shows it.
2. `components/semantic-analyzer/test/ai/miniforge/semantic_analyzer/prompts_test.clj`:
   a new `testing` block asserts both system prompts carry the paragraph.

## What this does not change

The policy gate no longer reports a public definition that no file uses.
The review phase reads the whole diff and can still report one, and so can
a human reviewer. Giving the judge the other changed files, or a list of
where each definition is used, would let the gate report it again; that is
a larger change, left to the operator.

The `policy-calibration` component keeps its own judge prompt and is not
touched. The fallback prompt in `semantic-analyzer`'s `templates`
namespace, used only when the resource is missing, is not touched.

## Testing Plan

1. `ai.miniforge.semantic-analyzer` test namespaces (changed-files, core,
   judge, parsing, prompts, selection): 32 tests, 171 assertions, 0
   failures.
2. The new `testing` block fails (3 failures) with the paragraph removed
   from either system prompt.

## Deployment Plan

Merges to main. The next run built from main uses the new prompt. No
configuration change.

## Related Issues/PRs

1. #2779: the judge takes a file's component from its path.
2. #2766: the judge reports every place a rule is broken.
3. #2697: the judge grades its findings; a minor one does not block.

## Checklist

1. [x] Tests added and passing.
2. [x] No change outside the judge prompt and its test.
3. [x] PR doc added.
