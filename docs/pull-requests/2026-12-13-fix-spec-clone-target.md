<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Never clone the working directory's repository for another repository's spec

## Overview

A governed or sandboxed run clones the repository it works on into a container. When the spec's repository has no
`origin` remote, the run is now refused. Before, it cloned the working directory's `origin`.

## Motivation

`sandbox-clone-target/infer-repo-url` tried the spec's repository first and then fell back to the working
directory's. With no `origin` in the spec's repository, the container held another project's code, and nothing said
so.

## Changes in Detail

1. `sandbox_clone_target.clj` `infer-repo-url`: uses the working directory's `origin` only for a spec with no source
   directory. A spec read from a file always has one.
2. `workflow_runner.clj`: a governed or sandboxed run with no URL to clone is refused before its context is built. A
   container without a clone would be an empty directory. The refusal comes before the backend preflight, whose own
   failure would hide the reason, and before the spec's work item is marked as started.
3. `sandbox.clj` `prepare-sandbox`: no longer handles a missing URL, since the run was refused before it.
4. `en-US.edn`: the message names the directory, and the two ways out: add the remote, or set `:spec/repo-url`.
5. `docs/user-guide/writing-specs.md`: says what `:spec/repo-url` defaults to.

### Behavior changes

1. A sandboxed run (`:spec/sandbox true`) with no repository to clone used to start in an empty container. It is now
   refused with the message above.
2. A local run needs no URL and is unaffected. Its worktree comes from the spec's repository on disk.

## Testing Plan

1. The CLI test namespaces that cover clone targets, sandboxes and governed runs pass.
2. With the old fallback put back, `sandbox-clone-target-test` fails. With the refusal removed,
   `governed-client-test` fails for a governed run and for a sandboxed one.

Not tested: a governed or sandboxed run with a real container.

## Deployment Plan

Ships with the next CLI build. No config or data migration.

## Related Issues/PRs

1. PR #2543 fixed the local case, and PR #2959 listed this one as not covered.

## Checklist

- [x] Unit tests fail with the old fallback restored and pass here
- [x] clj-kondo and stratum-lint clean on changed files
- [x] Base branch: `main`; depends on nothing
