<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): isolate the private stratum linter from the implementation worker

## Overview

Run the existing catalog factory inside a disposable container. Keep the pinned
private linter in a separate offline container and expose one operation over a local socket.
Run the repository's lint integration tests before supplying the model key.

## Motivation

The [AgentTrace worker](https://github.com/miniforge-ai/miniforge/actions/runs/50597513575/job/156124960442)
could not fetch the private stratum dependency. Both the gate and the commit
hook need the same check. A retry still runs the original checkout, including
its existing tool command.

## Changes in detail

- Before checking out Miniforge, mint a read-only installation token for
  `stratum-lint` alone. Fetch the pinned revision with no saved credential.
  Revoke the token even if checkout fails. Setup requires successful revocation.
- Run the factory on a copy of the public checkout in a pinned Linux Node
  image. Only the job directory is writable on the host. Mount the toolchain
  and the socket directory read-only. Drop capabilities and prohibit new
  privileges. Keep disposable signing inside the worker. Verify its commit in
  a separate invocation without the model key.
- Mount Java's resolved certificate store read-only. A [hosted signing
  preview](https://github.com/miniforge-ai/miniforge/actions/runs/51457976181)
  reached the commit hook but Java could not find trusted roots in the
  container. Run the workspace check before supplying model credentials so
  dependency resolution also exercises Java's TLS configuration.
- Keep a locked root entry in the worker's account file so the existing
  checkpoint checks can identify system directories. The [next signing
  preview](https://github.com/miniforge-ai/miniforge/actions/runs/51463264285)
  passed the Java check but rejected the owner of `/`. The worker still runs
  under its own nonzero ID. Its job and home directories are owner-only.
- Route the pinned `bb -Sdeps` lint invocation through a client. Check the
  dependency map and retain both autofix and plain checks. Leave all other
  invocations alone. The server accepts up to 64 file bodies per request and
  limits messages to 4 MiB. The client splits larger file lists into batches.
  Any failed exchange blocks the command. The server chooses fresh names, runs
  only the pinned linter with an empty home and returns rule codes, positions and fixed text.
  Caller paths, flags and environment stay outside the linter. A failed
  request cannot count as a pass.
- Run the parser without network access, credentials, repository or factory
  mounts. Give it a read-only root, limited memory, processes and CPU, and
  disposable scratch space. Only the socket directory is writable on the
  host. Tear down this container even if the worker fails. Signature
  verification runs without a linter.
- Copy only regular, bounded result and bundle files after the container
  exits. Preserve the publisher, independent comparisons and merge criteria.

## Testing plan

- Exercise the socket with the sender files and clean, malformed, fixable
  and over-budget examples. Check the closed-socket path.
- Check the workflow's token scope, early revocation, probe conditions and
  container mounts. Reject links from the worker at export.
- After merge, run the workflow on main with only `lint_probe` enabled.
  Check that the cycle, publication and comparison jobs skip and that the
  lint suite passes without a model request.

## Deployment plan

Keep recurring implementation off. Confirm the probe, then start a fresh
eligible attempt after the previous unpublished attempt expired. Verify
hosted comparison, review, CI, merge and signed adoption before enabling
the schedule. Revert this change to restore the prior worker setup if needed.

## Related work

[PR #3182](https://github.com/miniforge-ai/miniforge/pull/3182) added signed
evidence to manual retries. The [sender proposal](https://github.com/miniforge-ai/miniforge/commit/3f8433cb0ba3684653c6573d9664761eabdf8486)
remains separate from this infrastructure change.

## Checklist

- [x] Keep the private checkout and installation credentials outside the worker
- [x] Preserve normal hooks and independent publication
- [ ] Verify the manual probe and paid pilot on main
