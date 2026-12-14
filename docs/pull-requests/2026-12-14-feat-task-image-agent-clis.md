<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): install pinned claude and codex in the task images

## Overview

Both bundled task images now carry the agent CLIs a governed run starts inside the capsule:
`/opt/miniforge/bin/claude` (Claude Code 2.1.332) and `/opt/miniforge/bin/codex` (Codex 0.177.4). Each is
pinned by version and checked against the sha256 its publisher lists for that version and platform, before
it is installed. `/opt/miniforge/bin` is first on `PATH`.

## Motivation

N11 §6.1 and §6.2 require the agent CLI to run in the task capsule. The capsule exec PRs start the CLI with
the runtime's exec in the container, so the CLI has to be in the image. It comes from the image at fixed
paths, never mounted from the host, so what runs is what the image digest pins.

## Changes in Detail

### Sums and sources

1. Claude Code: the native build for the platform from
   `https://downloads.claude.ai/claude-code-releases/2.1.332/<platform>/claude`. The sums are the
   `platforms.<platform>.checksum` values in that version's `manifest.json`: `linux-arm64-musl` and
   `linux-x64-musl` for the Alpine image, `linux-arm64` and `linux-x64` for the Ubuntu one.
2. Codex: `codex-package-<target>.tar.gz` from the `rust-v0.177.4` release on github.com/openai/codex,
   checked against that release's `codex-package_SHA256SUMS`. Both images use the static musl targets
   (`aarch64-unknown-linux-musl`, `x86_64-unknown-linux-musl`), which run on glibc too.
3. The sums are `ARG`s at the top of each layer, as in the pinned tools before them. The build checks each
   download with `sha256sum -c` before it installs anything.

### `Dockerfile.task-runner` (Alpine)

1. Adds `libgcc`, `libstdc++` and `ripgrep`, which Claude's musl build needs, and sets
   `USE_BUILTIN_RIPGREP=0`.
2. Installs claude at `/opt/miniforge/bin/claude`, and the codex package under `/opt/miniforge/codex` with
   `/opt/miniforge/bin/codex` linked to its `bin/codex`. The package's voice resources are dropped.
3. Sets `DISABLE_AUTOUPDATER=1`, so claude does not replace the pinned build.

### `Dockerfile.task-runner-clojure` (Ubuntu)

The same layers, with the glibc claude build and no extra packages.

### `dockerfile-pins-test`

For each bundled Dockerfile, the number of `curl` or `wget` runs with an option must equal the number of
downloads the test reads, so a fetch written in a shape it does not read (Known Limit 8 of #3036) fails the
test instead of passing unread.

## Known Limits

1. The image contract PR sets the image's user and checks the fixed paths at acquire; this PR only puts
   the binaries there.
2. Cursor's CLI is not installed. Governed runs refuse it until it has a pinned release with a published
   sum.
3. Raising either version means copying the new sums from the publisher's files by hand.
4. Only the arm64 builds ran here. The amd64 sums come from the same published files; a wrong one fails the
   build.
5. Both images still run as root by default. Under `--read-only`, `codex --version` prints a warning that it
   cannot create its PATH aliases (a write under its home), then its version. The image contract PR gives the
   capsule user a writable home.

## Testing Plan

1. Both images built locally with podman 5.8.2 on arm64, none pushed. Each checksum step printed `OK`.
2. In each image, run with `--init --read-only --network=none`: `claude --version` printed
   `2.1.332 (Claude Code)` and `codex --version` printed `codex-cli 0.177.4` (after the warning in Known
   Limit 5).
3. Built images, none pushed:
   1. `docker.io/miniforge/task-runner:latest`: id `ff7eb3243b6a`, digest
      `sha256:5fd897525cb64486c87a42a2633b721fd2f06c079ae99ef74066f30ff82c2a45`.
   2. `docker.io/miniforge/task-runner-clojure:latest`: id `4d26ee8df73d`, digest
      `sha256:b0f682679b6eb018645456138c41eb8720f1917fd16a4803427bb8afa759eaef`.
4. `dockerfile-pins-test` (4 tests, 150 assertions, under babashka) passes on these Dockerfiles. It reads 2
   fetch steps in the Alpine image and 7 in the Ubuntu one, each checked against a sum the Dockerfile gives,
   and now asserts those counts match the Dockerfiles' `curl` and `wget` runs. A mutant that writes the
   claude fetch after `while`, a shape the test does not read as a download, fails that assertion for both
   images; on the test before this PR it stays green. The dag-executor brick suite on the final commit is
   reported in the PR description.

## Deployment Plan

An existing image under the same tag is kept (`ensure-image!` builds only a missing one). Rebuild it to get
the CLIs.

## Related Issues/PRs

1. #3036 (merged): pins every download in the task images and adds the pins test.
2. #2847: governed runs refuse a host agent CLI.

## Checklist

1. [x] Versions pinned; each sum is the publisher's, checked before install.
2. [x] Built locally, not pushed.
