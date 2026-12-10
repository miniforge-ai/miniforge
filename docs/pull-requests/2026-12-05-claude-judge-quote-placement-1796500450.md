<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): place a judge finding on the line it quotes before scoping it

## Overview

Policy-pack scoping demotes an LLM-judge finding to a warning when its
line lies outside the change. The judge reads each file without line
numbers and counts lines itself, so the `:line` it cites can sit a line
or two from the code it quotes under `:current`. When the cited line is
an added line and the quoted line is unchanged, a finding about
pre-existing code blocks the gate.

A judge finding is now placed before it is scoped. When its cited line
does not hold the first line of its quote, it moves to the nearest line
within two lines that does. It stays on its cited line when no near line
holds the quote, when two lines equally near do, or when it has no quote.
Placed findings carry the placed line in the blocking error and in the
warning message.

## Motivation

The Linux dogfood loop's run of `n09-credential-management` added a
`credential-store-path` def to `bases/cli/src/ai/miniforge/cli/app_config.clj`,
below the unchanged `(def ^{:stratum 0} state-file paths/state-file)` on
line 102. The diff added lines 103 to 106: a blank line, then the new
def. `policy-verify` blocked on a self-documenting-code finding at line
103 whose quote is the `state-file` def on line 102. An added blank line
outside every form counts as edited, so the finding blocked. On the next
round the implementer edited the unchanged `state-file` def to clear it.

Across the 51 verify checkpoints on the dogfood host, each finding's
quote was matched against the task branch's last commit before the
checkpoint. Of the 84 findings whose quote was found there, 61 cite the
quote's line, 21 cite a line one or two away (18 of them the line after
the quote), and 2 cite lines 82 and 158 lines away. The other 78
findings' quotes were not found in that commit, which may be a later
or earlier round than the one judged.

## Changes in Detail

1. New `policy_pack/placement.clj`:
   1. `citation-drift`, the offsets from a cited line that a quote may be
      on, nearest first: `[0 -1 1 -2 2]`.
   2. `placed-line` returns the nearest line within that window holding
      the quote's first line (trimmed, a trailing `...` or `…` dropped),
      or the cited line.
2. `policy_pack/scope.clj`:
   1. `file-scope` also keeps each changed file's line texts under
      `:line-texts`.
   2. New Layer 0 `placed` moves a finding to `placement/placed-line` when
      its file is in scope.
   3. `scope-entry` places every finding of a judge entry, then splits
      them as before. An entry with no finding outside the change keeps
      its placed findings.
   4. The namespace docstring says findings are placed first.
3. Tests:
   1. New `policy_pack/placement_test.clj`: a finding on its quoted line,
      one or two lines from it in either direction, the nearest of two
      holding lines, a quote out of the window, on no line or on two
      equally near lines, quote trimming and elision, and findings with
      no quote or no positive line.
   2. `policy_pack_scope_test.clj`: `findings-at` takes a map for a
      finding with a quote. New
      `a-finding-is-scoped-on-the-line-it-quotes-test`: a finding cited
      on an added blank line warns when it quotes the unchanged form
      above, and blocks on the new form's line when it quotes the new
      form below.

### Why a window, and why the quote's first line

A quote further than two lines from its cited line may be another
site's: a short quote such as `(let [` recurs across a file. The
measured drift is one or two lines. The window is an algorithmic
constant in code, like the redirect cap, not operator configuration.

The prompt asks for a code snippet of at most 120 characters. A snippet
can span lines or end in an ellipsis, so only its first line is matched,
and only as a substring of the file's line.

### Why not drop added blank lines from the change

An earlier version of this branch stopped counting an added blank line
outside every form as edited. That fixes the run's case but breaks the
opposite one: a judge that cites the blank line above a new form, about
that form, would then be demoted. Placing by quote handles both.

### Behavior changes

1. A judge finding whose cited line does not hold its quote, with the
   quote one or two lines away, is scoped, reported and blocked on the
   quote's line.
2. All other findings, and findings in files the gate cannot scope (no
   checkout, no base), are unchanged.

## Testing Plan

1. Against main's `scope.clj`, the new scope test fails: the finding
   quoting form `b` blocks, and the blocking finding names line 11.
2. All 27 gate test namespaces, with a UTF-8 locale and the DAC override
   capabilities dropped: 276 tests, 0 failures.
3. Replay of the run's round-1 findings against its commit: the
   `app_config.clj` finding moves from line 103 to 102 and is outside
   the change. The other seven findings keep their lines and still block.
4. `stratum-lint --fix` leaves the source files unchanged and the plain
   lint pass reports nothing. clj-kondo reports no errors or warnings.

## Deployment Plan

No migration. Only how `policy-verify` places judge findings changes.

## Related Issues/PRs

Found by the Linux dogfood loop (`n09-credential-management` run). The
line numbers come from the judge prompt in
`components/semantic-analyzer/resources/semantic_analyzer/judge-prompt.edn`,
which sends file content without line numbers. Numbering the lines there
is a separate change.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
