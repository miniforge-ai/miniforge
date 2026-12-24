# chore(standards): pin standards at 06b17cf and recompile the policy pack

## Overview

Moves the `standards/miniforge` pin from `3227f7a` to `06b17cf`, standards
`main` after miniforge-ai/miniforge-standards#161, 39 commits later, and
recompiles `components/phase/resources/packs/miniforge-standards.pack.edn`.
One test of the guidance tier read a cross-language example in the new
rule 002 text as a Rust rule; it now checks the Rust rules' behaviors
themselves.

## Motivation

Dogfood run 7 failed on five redirects, two of them from the reviewer agent
reading rule 211's "component" as the file's namespace. Standards #161
defines it as the Polylith brick. Runs read rule text from the compiled
pack, not the submodule, so the fix reaches them only through this pin and
recompile. The `bump-standards` workflow that should open this PR on each
standards push has no runs: standards' `notify-consumers` workflow, which
sends it the event, failed its last 30 runs with "Parameter token or
opts.auth is required", since `STANDARDS_DISPATCH_TOKEN` is not set. That is
why the pin fell 39 commits behind.

## Changes in Detail

| File | Change |
|------|--------|
| `standards/miniforge` | `3227f7a` to `06b17cf`. |
| `components/phase/resources/packs/miniforge-standards.pack.edn` | Recompiled with `bb standards:pack`: 63 rules, none failed. |
| `components/phase/test/ai/miniforge/phase/agent_behavior_test.clj` | `load-guidance-addendum-test` checked "no Rust" by searching the addendum for the word. Rule 002's behavior now names Rust in a cross-language example, so the test compares the addendum against the Rust rules' behaviors instead, and checks there are some. |

The pack diffed rule by rule against the one at `3227f7a`. Every rule keeps
its id, severity, phases and file globs. What changes for runs:

1. `:std/clojure` (210): the `(or (:k m) default)` rewrite is no longer
   applied automatically (`auto-fixable-default` false). The rewrite is not
   behavior-preserving for false values.
2. `:std/datever` (730): a new detection pattern. The rule audits only and
   scans only `build.clj`, `version.edn` and workflow files.
3. Rule text the judge and agents read, in 13 rules: 211 (component means
   the brick), 000, 002, 003, 004, 006, 050, 210, 400, 720, 721, 723 and 900.
   003, 006, 050 and 723 also change their enforcement message or title;
   no enforcement action changes.

## Testing Plan

1. `bb standards:pack` at `06b17cf`: 63 rules compiled, 0 failed.
2. Rule-by-rule pack diff of `:rule/severity`, `:rule/enforcement`,
   `:rule/detection`, `:rule/remediation`, `:rule/applies-to`: the two
   changes above, neither blocking.
3. Under babashka, the phase, knowledge and gate policy-pack tests that load
   the pack: before the test change, one failure in 117 tests, the "no Rust"
   check; after it, 117 tests, 549 assertions, none. With `:std/rust` added to the
   bootstrap seed, the new check fails.
4. The commit hook's brick tests.

## Deployment Plan

None beyond merge: runs load the pack from the classpath.

## Related Issues/PRs

1. miniforge-ai/miniforge-standards#161, the rule 211 wording.
2. miniforge-ai/miniforge#3290, the gate fix from the same run.

## Checklist

- [x] Pin is on standards `main`
- [x] Pack recompiled from the pinned commit
- [x] No enforcement action changes
