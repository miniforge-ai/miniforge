<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(tasks): a system-locale message catalog for bb tasks, used by `tasks/stratum.clj`

## Overview

bb tasks now have a message catalog. `tasks/config/bb-tasks/messages/system.edn`
holds the prose, and `tasks/task_messages.clj` looks it up with `(msg/t :key)`.
`tasks/stratum.clj`, the pre-commit stratum-lint step, routes all of its prose
through it. `work/bb-task-message-catalog.spec.edn` lists the other task files
as follow-up tasks.

- **Layer:** foundations (catalog and lookup helper) with their first consumer.
- **Base branch:** `main`. **Depends on:** nothing.

## Motivation

Rule 050 (`foundations/localization`, hard-halt) sends every emitted prose
string through a catalog, developer-facing ones into the system locale. It
has no exemption for bb tasks, but no bb task had a catalog, so no task could
comply. Finding 97 of the Linux dogfood loop was an agent inventing an
exemption. Two PR docs record the gap:
`2026-12-04-fix-llm-probe-tls-trust.md` left a dogfood warning out, citing
it and SL003 in `tasks/dogfood.clj`. #2831 kept the raw prose in
`tasks/stratum.clj` for the same reason.

## Changes in Detail

1. **`tasks/config/bb-tasks/messages/system.edn`** (new). Section
   `:bb-tasks/messages`. Keys are `:<task-ns>/<condition>`, plus three shared
   keys: `:severity/error`, `:severity/warning` and `:list/separator`. The
   file sits under `tasks/` because `tasks/` is already on every task's
   classpath (`bb.edn` `:paths`) and on the test JVM's (`deps.edn` `:test`),
   so neither file needs a new entry.
2. **`tasks/task_messages.clj`** (new). Namespace `task-messages`: `t` is
   `messages/create-translator` over that resource, the same loader the
   components use. It also exports `catalog-resource` and `catalog-section`,
   so the test reads the same file. `ai.miniforge/messages` was already on
   the bb classpath through `projects/bb-utils`.
3. **`tasks/stratum.clj`**. Its six prose `println` sites call `msg/t`.
   The list separator in the partially-staged notice comes from the catalog
   too. What stays literal is not prose: the git and stratum-lint arguments,
   the `"warn"` value read from `MINIFORGE_STRATUM_BUDGET_MODE` (a dispatch
   tag), and the subprocess output and exit codes (runtime values).
4. **`development/test/task_messages_test.clj`** (new). It reads every
   `tasks/*.clj` as forms and collects each qualified keyword in the key
   argument of a `msg/t` call, including keys chosen inline. It checks:
   - every called key has a catalog entry (a missing key renders its bare
     name, so nothing else notices);
   - every catalog entry has a caller (no dead copy);
   - every file in `migrated-tasks` (now `stratum.clj`) has no string literal
     inside a `println`, `print` or `printf` call;
   - `t` returns the catalog's entry.
5. **`work/bb-task-message-catalog.spec.edn`** (new) and the regenerated
   `work/QUEUE.md`. The spec gives the per-file conventions and 27 tasks.
   Six are namespace splits: after stratum-lint `--fix`, `commit_budget`,
   `dogfood` and `harvest` reach 6 layers, `work` 5, and `gh` and `pr_budget`
   4, and the pre-commit hook fails SL003 on any edit to them. Twenty are
   file migrations, and one covers the inline task bodies in `bb.edn`.
   Seven task files print no authored prose and get no task, and neither
   does `stratum_lint_files_test.clj`, whose only text is test assertions
   (rule 050: not emitted).

Import graph, all edges downward:
`stratum` → `task-messages` → `ai.miniforge.messages.interface`.

## Behaviour changes

The stratum-lint step's lines lose their emoji. Rule 060 (`ui-restraint`,
UI-012) forbids emoji as icons in CLI output, and the new catalog matches
its `**/messages/*.edn` glob, so ❌ became `Error:` and ⚠️ became `Warning:`.
The prefixes keep the severity the glyphs showed: every `Error:` line comes
just before the task exits nonzero, and every `Warning:` line lets it
continue. The words, runtime values and exit codes did not change:

```text
before: ❌ Stratified-design lint could not auto-fix — exit code: 1
after:  Error: Stratified-design lint could not auto-fix — exit code: 1
before: ⚠️  Skipping autofix for partially-staged file(s) — checking only: a.clj, b.clj
after:  Warning: Skipping autofix for partially-staged file(s) — checking only: a.clj, b.clj
```

No test or tool parses these lines. A search of `development/`, `projects/`,
`components/`, `tasks/` and `.github/` for them found nothing.

Alternatives rejected:

- A new `tasks-resources/` directory: two classpath lists (`bb.edn`, the
  `deps.edn` `:test` alias) to keep in step, for no gain over `tasks/`.
- A catalog file per task: one loader per task, against rule 050's one
  `system.edn` per brick.
- Copying the emoji into the catalog: a rule 060 violation in a new file.

## Testing Plan

1. `task-messages-test` and `lint-test` on the `:dev:test` classpath: 6
   tests, 24 assertions, 0 failures.
2. Each guard fails on the defect it targets. Removing
   `:stratum/autofix-failed` from the catalog fails the called-key test. An
   unused catalog entry fails the caller test. A raw `(println "…" exit)` in
   `stratum.clj` fails the print-literal test, and so does `(str/join ", " files)`.
3. Every print path in `stratum.clj` was run under bb against scratch files,
   again after merging #2831. Each printed the catalog text and kept its
   exit code: `restage!` (128), `lint-only-and-fail!` on a 4-layer file (1),
   `post-fix-lint!` blocking (1), the same with
   `MINIFORGE_STRATUM_BUDGET_MODE=warn` (0, prints `Warning:`),
   `post-fix-lint!` on a missing file (2), and `run-fix-step!` on an
   unparseable file through both `autofix-and-restage!` and `lint-files!`
   (1). `lint-files!` on a clean file and with no files prints nothing and
   exits 0.
4. `bb pre-commit` on each commit's staged set, and clj-kondo: 0 errors,
   0 warnings.

## Deployment Plan

Developer tooling only. No release or migration.

## Related Issues/PRs

- #2831 (merged first) moved the "could not auto-fix" line into a new
  `run-fix-step!`. This branch merged main and resolved the conflict there:
  that line calls
  `(msg/t :severity/error) (msg/t :stratum/autofix-failed {:exit exit})`.
- #2798 (merged while this PR was open) added `tasks/ci_stable_tag.clj`
  before the catalog existed, so the spec gives it its own migration task.
- Rule 050: `standards/miniforge/foundations/localization.mdc`.
- Rule 060: `standards/miniforge/foundations/ui-restraint.mdc`.

## Checklist

- [x] Catalog on the classpath bb gives tasks and the test JVM
- [x] Lookup helper on the shared messages loader
- [x] `tasks/stratum.clj` prints no prose literal
- [x] Test pins key coverage both ways and the migrated file's prose
- [x] Remaining task files listed in `work/bb-task-message-catalog.spec.edn`
