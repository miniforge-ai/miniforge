<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): a sandbox push to origin runs only when origin's push target reads as one configured URL

## Layer

`release-executor`: the sandbox push path in `sandbox` and `sandbox/commands`, and the release steps in `core` that
call it. Stacked on #3716, which adds the same check to host pushes.

## Overview

Before each sandbox push to origin (`sandbox/push-branch!`, `sandbox/force-push!`), the push's token retry, and the
ls-remote that stands in for a push (`sandbox/remote-branch-sha!`), the release reads where `git push origin` goes
inside the sandbox, with the reads of #3716 (`push-auth/push-target-refusal`), and refuses the command when git
config sets a remote group named origin, origin has no configured URL, a push URL holds a `%`, or a read fails or is
stopped. A refused command does not run, and its result carries `:refusal`.

Both sandbox pushes name origin and the full refspec `refs/heads/<branch>:refs/heads/<branch>`, as the host pushes
do, so `remote.origin.push` cannot map the branch to another ref, and `branch.<name>.pushRemote` and
`remote.pushDefault` do not pick the remote. `-u` still sets the branch's upstream to origin's branch. The pushes run
as argv vectors, not through `sh -c`.

The PR doc step's force push (`step-generate-pr-doc`) goes through `sandbox/force-push!`. A release whose push or
ls-remote is refused fails with the refusal as its failure type.

## Changes

1. `sandbox/commands`: `config-read-opts` (the exec opts without `:env`, under the config-listing deadline),
   `config-reader` (one memoized reader of the sandbox's git config per check) and `origin-target-failure`.
2. `sandbox/push-branch!`: the check before the push and again before the token retry; the full refspec in both, as
   an argv. `sandbox/force-push!`: the check, origin and the full refspec, as an argv.
   `sandbox/remote-branch-sha!`: the check before the URL comparison, with the reader the comparison uses.
3. `core/step-push`: a refused push or ls-remote fails the release with its `:refusal` as the type.
   `core/step-generate-pr-doc`: the force push calls `sandbox/force-push!` with the release's branch.
4. `core`: `step-write-pr-doc` and `render-pr-doc`, which no step calls, are removed with their tests.
5. `push-auth`'s namespace docstring covers the sandbox.

## Testing

1. `push-target-sandbox-test` (new): each sandbox command refused by the reads does not run; the reads run without
   the token's env and under the config deadline; the token retry runs only after a second check allows it; an
   interrupted read refuses the command; the force push names origin and the full refspec; an unsafe branch name
   runs no command.
2. `push-target-release-test` (new): a release over the fake remote with a remote group named origin, or no URL for
   origin, fails with that refusal's type, pushes nothing and opens no PR, with and without a run id.
3. `push-target-integration-test` (projects/miniforge/test): the sandbox pushes and ls-remote, run on this machine
   against fresh repositories and real git config, are refused for a remote group named origin, and both sandbox
   pushes move origin's branch, and nothing else, while `remote.pushDefault`, `branch.<b>.pushRemote` and
   `remote.origin.push` name another remote or ref.
4. `sandbox-test`, `core-sandbox-test`, `core-pipeline-test` and `fake-remote`: the push's full refspec and argv form,
   the PR doc's force push through `sandbox/force-push!`, and stubs that answer the reads.
5. Mutants, each caught: each of the three sandbox checks removed; the retry not checked again; the push or the force
   push without the full refspec; the PR doc's force push not going through `sandbox/force-push!`; a reader not shared
   within one check; the reads keeping the token's env; a refusal reported as `:push-failed`.
