<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase): read the file-loading limits from config

## Overview

`phase.file-context/load-files-in-scope` caps how many existing files a
phase loads into an agent's context, and how many lines each keeps. The
caps, 25 files and 500 lines, were a constant in code. They now come from
`config/phase/file-context.edn`, checked against a schema when the new
`phase.file-context-config` namespace loads (rule 007). The explore
phase's copy of the same two numbers is removed, so the file is the one
place they are set. The shipped values are the same, so nothing a run
does changes.

## Motivation

1. The limits bound how much existing code reaches an implementer's
   prompt on a host worktree. The context-budget series sizes that prompt
   against the model's window; the limits that feed it belong in config
   with the window settings, not in code.
2. Config-as-data (007) asks for a shipped file, a schema checked at load,
   and a fallback only for a missing key.
3. The explore phase carried the same 25 and 500 in its phase defaults
   and passed them on, so changing the limits meant changing two places.

## Changes in Detail

1. New `components/phase/resources/config/phase/file-context.edn`:
   `:file-context/max-files 25` and `:file-context/max-lines-per-file 500`,
   with a comment saying which phases use them.
2. New `ai.miniforge.phase.file-context-config`:
   1. `default-limits`, the shipped values, used for a key the file leaves
      out.
   2. `FileContextConfig`: both limits are positive whole numbers.
   3. `configured-limits` checks a parsed file with `m/coerce` over the
      defaults merged with the file, and throws on a bad value.
   4. `limits`, loaded at namespace load through
      `config/load-config-resource`, which throws on a missing or
      malformed file.
3. `phase.file-context`:
   1. `load-files-in-scope` merges a caller's opts over
      `file-context-config/limits`, as it did over the constant.
   2. The `defaults` constant is removed. Nothing else referred to it.
   3. The config lives in its own namespace because adding it to
      file-context.clj made that file use 4 layers, over stratum-lint's
      limit of 3 (SL003).
4. `phase-software-factory.explore`:
   1. `default-config` no longer sets `:max-files 25` and
      `:max-lines-per-file 500`.
   2. `enter-explore` passes only the limits its phase config sets to a
      value, so with none set the configured limits apply. A limit set to
      nil is left out: passed on, it would replace the configured limit
      and `take nil` would throw. A phase config that sets them still
      overrides them, as before. No shipped workflow sets them.

Not changed here: in governed mode, the implement phase reads files in
scope through the capsule (`implement-context/load-files-from-capsule`),
which applies no file or line limit. A separate PR adds a bounded reader
there. It should read `file-context-config/limits`, so both paths share
one set of limits.

## Testing Plan

1. New `file_context_config_test.clj`:
   1. Both limits from config are used, the shipped file's values are the
      ones loaded, `load-files-in-scope` keeps to configured limits of 2
      files and 3 lines, and a caller's limits win over the configured
      ones.
   2. A missing key falls back to the shipped value, and a limit of 0, -1,
      1.5, "25" or nil throws, for each key.
2. New `file_context_config_load_integration_test.clj` in
   projects/miniforge, since reloading a namespace took over 100 ms in the
   brick: limits given as the namespace loads are the ones it holds, a
   reload from the shipped file restores them, and a bad limit stops the
   namespace loading.
3. `explore_test`: with no limits in its phase config, explore passes no
   limits, with limits set it passes exactly those, and a limit set to nil
   is left out.
   The existing test this PR changes is renamed
   `test-explore-loads-the-files-in-scope-from-the-execution-input`, with a
   "given … → …" description (testing/standards.mdc). After the rename the
   explore tests pass: 2 tests, 6 assertions,
   0 failures.
4. Run through the shared JVM lock: the two new namespaces with the
   file-context and explore tests. 6 tests, 32 assertions,
   0 failures. The new brick tests take under 4 ms each.
5. Mutants, each written to disk, run, and restored. All 11 were killed:
   1. `configured-limits` ignoring the file.
   2. `configured-limits` not checking it.
   3. The fallback winning over the file's max-files.
   4. max-lines-per-file read from the max-files key.
   5. `limits` not loaded from the file.
   6. `load-files-in-scope` using constants instead of `limits`.
   7. `load-files-in-scope` ignoring a caller's limits.
   8. Explore passing no limits from its phase config.
   9. Explore passing its whole phase config.
   10. Explore putting its own 25 and 500 back.
   11. Explore passing a limit set to nil.
6. After the mutants were restored, the same run had 0 failures. No test
   ran `gh`.
7. clj-kondo: 0 errors and 0 warnings on the changed Clojure files.
   stratum-lint passes on them.

## Deployment Plan

No migration. The shipped file holds the old values. A deployment that
puts a bad limit in its own `config/phase/file-context.edn` now fails at
startup.

## Related Issues/PRs

1. Part 4 of the implementer context-budget series: 1 shares the shed
   manifest, the prompt-size event and the window settings between the
   planner and reviewer; 2 wires the implementer; 3 budgets its submission
   retry and repair prompts.
2. #3276 (open) turns `load-files-in-scope` into `load-files-with` in the
   same `file_context.clj` and edits `explore.clj`. Whichever lands second
   resolves the overlap, keeping `file-context-config/limits` as the
   limits both read.

## Checklist

1. The limits come from a shipped EDN with a schema checked at load.
2. A missing key falls back to the shipped value; a bad value throws.
3. A caller's opts still win over the configured limits.
4. No reference to the removed `defaults` remains.
5. The two limits are set in one place.
