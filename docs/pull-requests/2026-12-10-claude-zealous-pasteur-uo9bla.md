<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: poly runs the tests of eleven bricks no project tested

## Overview

`known-untested-bricks` in `scripts/test-since-stable.bb` listed thirteen
bricks whose tests neither `bb test` (pull requests) nor `bb test:poly`
(`poly test :all`, main) ran. This PR gives eleven of them a project
that tests it. Every one of their tests passes; none needed a fix.
The other two, `datalevin` and `pipeline-pack-store`, stay on the list
with the reason beside them: testing them would change the Datalevin
version every brick in their project is tested against (see below).

- `components/release-executor` is in `miniforge`, `miniforge-core` and
  `miniforge-tui`, but its `deps.edn` declared no `:test` alias, so
  `poly info :all` showed `s--` in each. It now declares one, as #2691
  did for three bases.
- Ten of the twelve that were in no project are now test-only bricks:
  a `:local/root` under their project's `:aliases :test :extra-deps`.
  No base requires any of them, so no product ships them. Poly tests
  them there; the uberjar, which `build.clj` builds from `:deps` only,
  leaves them out.

## Motivation

The untested-brick check from #2655 made `bb test` fail when a brick
has tests that no project runs, and listed the sixteen such bricks on
main so the check could land. Then #2691 fixed three bases. This PR
fixes eleven of the remaining thirteen. Their tests had never run in
CI, so a regression in any of them would have merged unseen.

## Changes in Detail

### Where each brick is tested

| Brick | Project | Why there |
|---|---|---|
| `release-executor` | `miniforge`, `miniforge-core`, `miniforge-tui` | Already in all three; the new `:test` alias puts its tests on their classpaths |
| `dataset` | `data-foundry` (test-only) | Imported with Data Foundry (#474) |
| `dataset-schema` | `data-foundry` (test-only) | Only `dataset` requires it |
| `metric-registry` | `data-foundry` (test-only) | Imported with Data Foundry; only `pipeline-pack` requires it |
| `pipeline-pack` | `data-foundry` (test-only) | Imported with Data Foundry |
| `adapter-miniforge` | `miniforge` (test-only) | Control-plane adapter; `control-plane` and `control-plane-adapter` are in `miniforge` |
| `buzzword-bingo` | `miniforge` (test-only) | Library whose first planned consumer is the CLI; that PR has not landed |
| `gate-classification` | `miniforge` (test-only) | #552 prototype; `loop`, which it implements a protocol of, is in `miniforge` |
| `policy-calibration` | `miniforge` (test-only) | Run by `bb policy:calibrate` and `bb policy:gate-check` through `-M:dev`; `llm` and `policy-pack` are in `miniforge` |
| `pr-scoring` | `miniforge` (test-only) | N5-delta-2 producer, not wired to a runtime yet |
| `workflow-security-compliance` | `miniforge` (test-only) | #552 prototype workflow (issue still open) |

Each test-only brick's interface dependencies are already in the
project that tests it. Compared with main, `clojure -A:test -Spath`
gains only the new bricks' `src` and `resources` directories: no jar
and no other brick. (`dataset` and `dataset-schema` were already on
`data-foundry`'s test classpath through `data-quality`'s and
`pipeline-runner`'s `deps.edn`, but poly did not count them as the
project's.)

Options considered:

- Each brick in its project's `:deps` and `:necessary`, as
  `adapter-claude-code` is. Rejected: it puts code nothing calls in the
  product's uberjar. For `workflow-security-compliance` it also adds a
  workflow to the product's registry, which discovers every
  `workflows/*.edn` on the classpath, without the phase interceptors the
  workflow needs: nothing loads its interface namespace, which registers
  them.
- A new project for bricks no product ships. Rejected: it needs every
  transitive brick listed again and its own CI run, to test bricks two
  existing projects already hold the dependencies of.
- Test-only bricks (chosen): nothing that ships changes, and each test
  classpath gains only the bricks' own directories. Moving a brick to
  `:deps` belongs with the change that gives it a consumer.

None of the tests is obsolete: each tests a brick that is still in the
workspace.

### Not tested yet: `datalevin` and `pipeline-pack-store`

Both belong in `data-foundry` with the other Data Foundry bricks.
`data-foundry` also contains `artifact`, whose `deps.edn` pins
`datalevin/datalevin` 0.9.16; the uberjar ships that version. The
`datalevin` brick pins 0.10.18, and `pipeline-pack-store` requires
`datalevin`. With either on the project's test alias, tools.deps picks
0.10.18 for the whole test classpath, and with it newer jackson
(2.18 to 2.21), nippy (3.4.2 to 3.7.0-beta1), transit and sci. Every
`data-foundry` brick's tests would then run against jars its uberjar
does not ship. `miniforge`, `miniforge-core` and `miniforge-tui` contain
`artifact` too.

Probed with both added: their tests pass (2 and 6 tests), and so does
every other `data-foundry` brick's apart from the root-only failures
below. The fix is to pin one Datalevin version for `artifact` and
`datalevin`, which changes what four products ship; that belongs in its
own PR. Until then the two stay in `known-untested-bricks`, each with
that reason.

### Files

- `components/release-executor/deps.edn`: `:aliases {:test {:extra-paths
  ["test"]}}`.
- `projects/data-foundry/deps.edn` (four bricks),
  `projects/miniforge/deps.edn` (six): the test-only bricks under
  `:aliases :test :extra-deps`.
- `workspace.edn`: each project's `:necessary` lists its test-only
  bricks that no other brick in the project requires. Without it
  `poly check` prints warning 207 ("Unnecessary components were found")
  for `dataset` and `pipeline-pack` in `data-foundry` and for all six in
  `miniforge`.
- `scripts/test-since-stable.bb`: `known-untested-bricks` holds only
  `datalevin` and `pipeline-pack-store`, with the reason as a comment.
  Its docstring now says an entry needs one.

## Testing Plan

- Each brick through its project:
  - `clojure -M:poly test project:<p> brick:release-executor` for
    `miniforge`, `miniforge-core` and `miniforge-tui`: 18 namespaces,
    317 tests, 944 assertions, 0 failures in each.
  - `clojure -M:poly test project:data-foundry
    brick:dataset:dataset-schema:metric-registry:pipeline-pack`:
    7 namespaces, 36 tests, 132 assertions, 0 failures.
  - `clojure -M:poly test project:miniforge
    brick:adapter-miniforge:buzzword-bingo:gate-classification:policy-calibration:pr-scoring:workflow-security-compliance`:
    23 namespaces, 114 tests, 438 assertions, 0 failures.
- Every brick of the four changed projects (`poly test project:<p>
  :all-bricks`), to catch a new test or classpath entry breaking
  another brick's tests in the same JVM, as cli's did to event-stream's
  in #2691:

  | Project | Namespaces | Tests | Assertions | Failures |
  |---|---|---|---|---|
  | `miniforge` | 1399 | 11116 | 59278 | 19 |
  | `miniforge-core` | 1015 | 8157 | 47108 | 14 |
  | `miniforge-tui` | 1302 | 10242 | 56464 | 19 |
  | `data-foundry` | 431 | 3410 | 19179 | 8 |

  On a main worktree, `miniforge` ran 1358 namespaces and 10685 tests
  with the same 19 failures. The branch adds exactly the 41 namespaces
  and 431 tests above. Every failure is in a brick this PR does not
  touch and comes from the sandbox the suites ran in:
  - `event-stream` (`layout-tail-test`, `live-retention-test`, 8) and
    `workflow` (`run-owner-lock-test`, 1) make a directory unreadable
    with chmod and expect the read to fail; the suites ran as root.
  - `gate` (`no-secrets-test`, `stale-references-test`, 3) and
    `phase-software-factory` (release tests, 5) use non-ASCII file
    names; `LANG` was unset, so the JVM encoded paths as ASCII. With
    `LANG=C.UTF-8`, `poly test project:miniforge
    brick:gate:phase-software-factory` ran 68 namespaces and 694 tests
    with 0 failures.
  - `lsp-mcp-bridge` (`installer-integrity-test`, 2): the sandbox's tar
    and symlink handling, as #2691 recorded.

  `miniforge-core` lacks `phase-software-factory`, and `data-foundry`
  holds only `event-stream` of these bricks, so each fails that subset.
- `bb test:integration` and CI's restored-workflow-failure step, which
  run `projects/miniforge` tests on its `:test` alias and so see the
  test-only bricks:
  - `bb test:integration`: `agent-environments` 16 tests, 0 failures;
    `miniforge` 906 tests, 7 failures and 1 error. Main fails the same
    eight. Two are `file-durability`'s retained-peer tests, whose
    directory name is non-ASCII; with `LANG=C.UTF-8` they pass. Six are
    `subprocess`'s `stop-tree-integration-test`, which kills process
    trees and fails here with or without `LANG`.
  - The restored-workflow-failure step (`clojure -M:test` in
    `projects/miniforge`, its two namespaces): 2 tests, 21 assertions,
    0 failures.
- The untested-brick check `bb test` runs first, called directly:
  `{:unlisted [] :stale []}` here; on main with an empty list it names
  exactly the thirteen bricks.
- Test classpaths compared with main (`clojure -A:test -Spath` in each
  changed project, sorted and diffed): only the new bricks' directories
  are added, nothing removed.
- `poly check`: OK, no warnings.
- Each step of `bb pre-commit` (commit-budget, `poly check`, lint:clj,
  lint:stratum, fmt:md, test:precommit, test:graalvm) on each commit.

## Deployment Plan

Test configuration only. No uberjar changes: `build.clj` builds from a
project's `:deps` and `:paths` and never reads its `:test` alias. CI
runs the new tests from the next push: release-executor's once in each
of three projects, the others once each.

## Base branch

`main`. Depends on no open PR.

## Related Issues/PRs

- #2655: the untested-brick check and the list this PR shortens.
- #2691: the three bases' `:test` aliases.
- #552: the open question `gate-classification` and
  `workflow-security-compliance` prototype an answer to.
- #1304: added the `datalevin` brick at 0.10.18 while `artifact` kept
  0.9.16.

## Checklist

- [x] Each brick's tests pass through its project
- [x] `poly check` OK, no warnings
- [x] `known-untested-bricks` holds only bricks with a written reason
- [x] Full suites of the four changed projects: failures match main
- [x] `bb pre-commit` steps on each commit
- [ ] CI green
- [ ] Copilot review addressed
