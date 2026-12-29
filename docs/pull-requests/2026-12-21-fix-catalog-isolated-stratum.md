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
hook need the same check. The earlier attempts expired. A fresh attempt uses the
current checkout, including the lint transport shared by the gate and hook.

## Changes in detail

- Before checking out Miniforge, mint a read-only installation token for
  `stratum-lint` alone. Fetch the pinned revision with no saved credential.
  Revoke the token even if checkout fails. Setup requires successful revocation.
- Fetch full source history after planning. Check out the event SHA explicitly.
  This leaves the protected main branch's freshly fetched tip reachable when
  planning selected a newer baseline than the event. A bundle may require
  that baseline. The host still runs trusted tasks from the event revision.
- Run the factory on a copy of the public checkout in a pinned Linux Node
  image. Only the job directory is writable on the host. Mount the toolchain
  and the socket directory read-only. Drop capabilities and prohibit new
  privileges. Issue a one-use key immediately before starting the worker.
  The host keeps the trusted public key outside all worker mounts. The
  worker deletes its private file on loading the key into its local agent.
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
- Use the repository's socket transport through the normal lint task.
  The worker sees only the read-only socket mount. The client sends source
  bodies. The factory adds only the lint socket variable to the agent
  environment allowlist. No launcher shadows Babashka, and no shell or
  Clojure is generated.
- Read the digest, worker layout, resource limits and startup policy from
  `tasks/resources/config/catalog-isolation.edn`. Reject missing or malformed
  values before starting either container. The two roles share the digest.
- Run the parser without network access, credentials, repository or factory
  mounts. Give it a read-only root, limited memory, processes and CPU, and
  disposable scratch space. Only the socket directory is writable on the
  host. Tear down this container even if the worker fails.
- After container exit, copy only regular, bounded result and bundle files.
  Reject links and pipes before reading any JSON. For prepared results, fetch
  the bundle's HEAD into the original runner checkout without checking out
  worker code. Require a good Git signature for the issued principal and the
  exact commit in the receipt. The verifier uses the trusted checkout's
  tasks, executables and Git configuration. It gets no model key.
- Preserve the publisher, independent comparisons and merge criteria.

## Review boundaries

The task graph runs from `catalog-isolation` to `catalog-host` to
`catalog-container`. Configuration validation lives in `catalog-policy`.
Only the host starts or removes containers. Only the execute phase opts into
the model environment.

Review the runner mounts explicitly. The job and IPC directories live in
runner temporary storage. The tool checkout, task directory, credentials-free
account file, Babashka, clj-kondo, GitHub CLI, JDK, public trust store and
Clojure CLI are read-only where mounted. Neither role receives the runtime
socket. A nonzero process UID does not establish a rootless Docker daemon.

## Testing plan

- Exercise the socket with the sender files and clean, malformed, fixable
  and over-budget examples. Check the closed-socket path.
- Check the workflow's token scope, early revocation, probe conditions and
  container mounts. Reject links, pipes and oversized files before parsing.
  Check receipts against a real signed bundle and reject mismatched commits
  and signatures without a trusted key.
- After merge, run the workflow on main with only `lint_probe` enabled.
  Check that the cycle, publication and comparison jobs skip and that the
  lint suite passes without a model request.

## Deployment plan

Keep recurring implementation off. Confirm the probe, then start a fresh
eligible attempt after the previous unpublished attempt expired. Verify
hosted comparison, review, CI, merge and signed adoption before enabling
the schedule. Revert this change to restore the prior worker setup if needed.

## Related work

Base branch is `main`. Depends on the isolated lint transport in
[#3313](https://github.com/miniforge-ai/miniforge/pull/3313).

[PR #3182](https://github.com/miniforge-ai/miniforge/pull/3182) added signed
evidence to manual retries. The [sender proposal](https://github.com/miniforge-ai/miniforge/commit/3f8433cb0ba3684653c6573d9664761eabdf8486)
remains separate from this infrastructure change.

## Checklist

- [ ] Get current-head review of the host mounts and token boundary
- [x] Keep the private checkout and installation credentials outside the worker
- [x] Preserve normal hooks and independent publication
- [ ] Verify the manual probe and paid pilot on main
