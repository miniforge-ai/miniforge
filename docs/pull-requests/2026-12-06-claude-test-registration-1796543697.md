<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(bb-test-runner): bb test fails when no project runs a brick's tests

## Overview

`poly test` runs a brick's tests only through a project that contains
the brick, and only from the test paths the brick's own `deps.edn`
declares under `:aliases :test :extra-paths`. `bb test` asks Polylith for the changed or affected projects
with `skip:dev`, so the development project never counts. A brick that
no project under `projects/` contains, or that does not declare its
`test` directory, has its tests skipped, and `bb test` still passes.

`bb test` (`scripts/test-since-stable.bb`) now checks this before it
plans the run. It exits 1 and names each brick that has tests but that
no project tests. It lists only bricks missing from
`known-untested-bricks`, the sixteen such bricks on main today. It also
exits 1 when a listed brick is no longer untested, so the list only
shrinks.

## Motivation

In the Linux dogfood loop, run 25 (ariadne-attested-contracts) added a
`contract-manifest` component with tests but put it in no project.
Verify's `:tests-pass` gate passed: verify runs `bb test`, and the plan
never loaded the new tests. The same `bb test` runs on pull requests in
CI, so a PR adding such a brick would pass the same way.

Main has sixteen such bricks. Neither `bb test` (pull requests) nor
`bb test:poly` (`poly test :all`, main) runs their tests. Twelve are in
no project: `poly info :all` shows `---` for each in all eight projects
and `st-` in development.

- `components/adapter-miniforge`
- `components/buzzword-bingo`
- `components/datalevin`
- `components/dataset`
- `components/dataset-schema`
- `components/gate-classification`
- `components/metric-registry`
- `components/pipeline-pack`
- `components/pipeline-pack-store`
- `components/policy-calibration`
- `components/pr-scoring`
- `components/workflow-security-compliance`

Four are in projects but declare no test path in their own `deps.edn`,
so `poly info :all` shows `s--` (source only) in each project that
contains them:

- `bases/cli`
- `bases/lsp-mcp-bridge`
- `bases/mcp-context-server`
- `components/release-executor`

Each needs a project that tests it, or a decision that it should have
no tests. This PR does not make that call. It lists them so the check
can land, and the stale-entry rule fails the check once a project tests
one of them.

## Changes in Detail

1. `bb-test-runner/project-bricks` (new): `project-tested-bricks` returns
   the bricks a project tests: the `:local/root` bricks in its `:deps` and
   its `:test` alias's `:extra-deps` (Polylith's test-only bricks), less
   those its `:test` settings in `workspace.edn` exclude or, given an
   `:include`, leave out. `deliberation-lab` excludes `llm` this way.
   It reads a `:local/root` as a brick the way Polylith does: only a
   path starting `../../bases/` or `../../components/`, with the rest of
   the path as the brick's name. A coordinate Polylith would not read as
   a brick, such as `../components/x`, does not count as tested.
2. `bb-test-runner/test-registration` (new):
   - `bricks-with-tests` lists the bricks under `bases/` and `components/`
     whose `test` directory holds a `*_test.clj` or `*_test.cljc` file.
   - `workspace-tested-bricks` unions `project-tested-bricks` over every
     `projects/*/deps.edn`, then keeps the bricks whose own `deps.edn`
     lists `test` under `:aliases :test :extra-paths`
     (`declares-test-dir?`), where Polylith's `brick-paths` reads a
     brick's test roots. When `workspace.edn` or a project's or brick's
     `deps.edn` cannot be read, or lacks the shape the check reads, it
     returns an `:invalid-input` anomaly naming the file instead.
   - `untested-brick-findings` compares the two against the known list
     and returns `{:unlisted [...] :stale [...]}`.
   - Two report functions render the findings.
3. `bb-test-runner/workspace-config` (new) reads these files at that
   boundary (dewey 004). Malli schemas in `bb-test-runner/schema` (new)
   cover the parts the check reads: each project's `:test` `:include`
   and `:exclude` in `workspace.edn`, the coordinates in a project's
   `:deps` and `:test` alias, and a brick's `:test` `:extra-paths`. A
   coordinate that is not a map, or an `:exclude` that is not a list of
   names, is reported instead of silently dropped. bb-test-runner now
   depends on `anomaly` and `malli`, which `bb-utils` already carries.
4. The report text is in a new system catalog,
   `config/bb-test-runner/messages/system.edn`, read through
   `bb-test-runner.messages` and the shared `messages` component
   (dewey 050). bb-test-runner now depends on `messages` and ships
   `resources`. `projects/bb-utils`, the root `:dev` alias and the
   `miniforge` bb task's paths list them.
5. `interface.clj` exposes `bricks-with-tests`, `workspace-tested-bricks`,
   `untested-brick-findings` and the two reports.
6. `scripts/test-since-stable.bb`: `exit-on-untested-bricks!` runs after
   argument parsing, before the stable-tag check and the plan, so it
   applies to `bb test` and to every `test:since-stable` task, the
   diagnostic `subset`, `expand` and `bisect` modes included. It prints
   the report, or the anomaly's message, to stderr and exits 1. The
   report has no clojure.test summary, so
   verify records a parse error and sends the implementer back with the
   report in its output preview. The text matches neither verify's
   no-tests pattern nor its rate-limit pattern.

### Scope

The check reads `deps.edn` and `workspace.edn` itself rather than asking
Polylith, so `bb test` starts no extra JVM; on main it takes under 0.1s.
It does not model Polylith settings that `workspace.edn` does not use
today, such as profiles. It looks for test namespaces only under a
brick's `test` directory and requires that directory itself among the
declared test paths. A brick declaring only a subdirectory, such as
`test/clj`, would be reported untested although Polylith runs its tests.
No brick does that today, and the failure is loud rather than silent.

## Testing Plan

1. New unit tests, `project-bricks-test` and `test-registration-test`
   (12 tests, 34 assertions):
   - `:exclude`, `:include` and the `:test` alias;
   - non-brick roots, and roots Polylith does not read as bricks;
   - a malformed `workspace.edn`, a malformed coordinate, a malformed
     brick `:extra-paths` and unreadable EDN, each returning an anomaly
     that names the file;
   - unlisted and stale findings;
   - a temporary workspace with two projects, an exclusion, a brick
     that declares no test path and a development project, none of which
     count;
   - `declares-test-dir?` on `test`, `./test` and other paths;
   - the catalog keys resolve.
   The catalog test fails when the component's `resources` are off the
   classpath.
2. All bb-test-runner tests on the JVM (`:dev:test`), 48 tests, 0
   failures; under bb, the two new namespaces pass. `poly test
   project:bb-utils brick:bb-test-runner` passes, so the project's
   classpath carries `messages` and the catalog.
3. On main's tree the check passes, and with an empty known list it
   names the same sixteen bricks that `poly info :all` shows tested in
   no project. With a probe brick
   `components/zz-probe` holding one test namespace, `bb test` exits 1
   in under a second, before planning, naming only that brick.
4. Against run 25's output worktree, the findings are
   `{:unlisted ["components/contract-manifest"] :stale []}`.
5. `poly check` OK. `bb check:bb-classpaths` and
   `bb check:resource-collisions` pass. clj-kondo reports nothing.
   `stratum-lint --fix` leaves every changed Clojure file unchanged.

## Deployment Plan

No migration. A pull request that adds a brick with tests but puts it in
no project now fails `bb test` in CI and in verify until a project
contains the brick. Repositories that consume `bb-utils` get the
`messages` component through it.

## Related Issues/PRs

Found by the Linux dogfood loop (run 25, ariadne-attested-contracts).

## Checklist

- [x] Regression test fails on the previous code (the check and its
      namespaces are new; the probe and run-25 worktree show the gap)
- [x] Adversarial review and pinned-standards check
