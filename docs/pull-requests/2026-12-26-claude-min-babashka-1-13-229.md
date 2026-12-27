<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(bb): raise the minimum Babashka to 1.13.229, which resolves deps without Java

## Overview

`bb.edn`'s `:min-bb-version` goes from 1.12.215 to 1.13.229. From 1.13.221,
Babashka resolves `bb.edn`'s dependencies without starting Java. Before that it
starts Java to resolve them, again in each fresh checkout.

`lint_gate_commands_test` checks that the `:lint` gate's linters start no Java.
It now points `JAVA_CMD` at its failing `java` as well as putting that `java`
first on `PATH`. Babashka takes Java from `JAVA_CMD` before `PATH`, so a
machine that exports `JAVA_CMD` passed the test even when a linter started
Java.

## Motivation

The `:lint` gate gets a `:bb-classpaths` linter in #3472. For each `bb` task it
starts a child `bb -e` in the checkout, and that child resolves `bb.edn`'s
`:deps`. A resolved `:local/root` dependency is cached by its full path, so a
fresh checkout, such as each task worktree in a miniforge run, resolves again.
On 1.12.215 that started Java 4 times per checkout, inside the linter's 120 s
limit. On 1.13.229 it starts none.

This change was part of #3472. It moves here because #3472 is over the
600-line PR budget, and nothing in it needs the linter.

## Changes in Detail

| File | Change |
|------|--------|
| `bb.edn` | `:min-bb-version` 1.12.215 to 1.13.229: the version measured to start no Java, and CI's pin until #3495. CI now pins 1.13.232. |
| `docs/platform-support.md` | Names the new minimum and says which Babashka starts Java to resolve `bb.edn`'s dependencies. |
| `development/test/lint_gate_commands_test.clj` | Sets `JAVA_CMD` to the failing `java` too, and its docstring says why. |
| `components/audit-sink/.../entry.clj`, `components/gate/.../stale_references/unevaluated.clj` | Two docstrings called 1.12.215 the minimum. They keep the reason the class is matched by name and drop that phrase. |

The order Babashka looks for Java in is deps.clj's `get-java-cmd`: `JAVA_CMD`,
then `java` on `PATH`, then `JAVA_HOME` only when `PATH` has none.

`.github/workflows/ci.yml` reads the minimum from `bb.edn`, so its
minimum-version job now installs 1.13.229. `.github/workflows/release.yml`
writes the minimum into the Homebrew formula's `mf` launcher, which refuses an
older Babashka.

## Testing Plan

- [x] In this worktree, a fresh checkout: Babashka 1.12.215 prints
  `WARNING: this project requires babashka 1.13.229 or newer` and starts Java
  to resolve `bb.edn`'s dependencies. Babashka 1.13.229 runs `bb -e` with no
  warning and no Java.
- [x] The 1.13.221 changelog entry reads "Resolve dependencies without a JVM by
  default".
- [x] On the JVM, `lint-gate-commands-test`: 1 test, 4 assertions, 0 failures.
- [ ] CI, including the minimum-version job on 1.13.229.

## Deployment Plan

- A checkout run on Babashka older than 1.13.229 prints the warning above. CI
  pins 1.13.232.
- From the next release, the Homebrew `mf` launcher exits on Babashka older than
  1.13.229 and says to run `brew upgrade babashka`.
- No data or configuration migration.

## Related Issues/PRs

- #3472: the `:bb-classpaths` linter, which needs this minimum. It merges after
  this PR.
- #3495: CI's pinned Babashka 1.13.229 to 1.13.232.

## Checklist

- [x] One concern: the minimum Babashka version and the test that checks the
  `:lint` gate starts no Java
- [x] No code change beyond the version and two docstrings
- [x] Docs updated
- [x] JVM tests and pre-commit hook
