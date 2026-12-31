<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): the git helper runs the image id its own build wrote

## Overview

`git-helper/prepare-image!` now builds the helper's image from its bundled
Dockerfile in this process and runs the id that build wrote to its
`--iidfile`. It no longer accepts any local image tagged with the helper's
name. The build, the kept id and the single-flight claim come from
`gateway-image/ensure-image!`, which takes an image key: the gateway's calls
name no key and behave as before; the helper's name `:git-helper`.

## Motivation

Before this change the helper's preparation ran `image/ensure-image!`, which
builds only when no image carries the helper's tag, then resolved the digest
of whatever image held that tag. The only check on that image was its
`ai.miniforge.sidecar` label, which any image can carry. The gateway image
already avoids this: it is built by id once per process and never found by
name. The helper now uses the same path.

## Changes in Detail

1. `oci-cli.gateway-image`:
   1. `build!` and `ensure-image!` gain an image-key arity. The image key picks
      the Dockerfile (`images/dockerfile`) and the `-t` tag
      (`images/image`). The existing arities pass `:gateway`, so the gateway's
      argv, codes and messages are unchanged.
   2. `built-ids` is keyed by `[image-key runtime-kind executable
      context-sha256]`, so each image's id is kept apart.
   3. `still-building` names the image of the key it was given.
   4. That failure, when the runtime's store does not hold the built id, keeps
      its code, message and `:reason`, and its data gains `:reason-code`
      `not-in-store-code`. New `not-in-store?` reads that keyword, not the
      message text.
   5. The namespace docstring says it now covers two images and that its name
      stays.
2. `oci-cli.git-helper/prepare-image!`:
   1. Calls `gateway-image/ensure-image!` with the settings' `:image-key`, with
      `:prepare-timeout-ms` as both the wait and the build bound, inside the
      existing `with-acquisition-timeout`.
   2. Reads `image/image-identity` of the built id. The identity's id must equal
      the built id (`:git-helper/image-not-local` otherwise) and its label must
      name the image key (`:git-helper/image-unmarked` otherwise).
   3. Maps a failure: a build still running when the wait ends is the existing
      `:timeout` naming the image; an id the store does not hold is
      `:git-helper/image-not-in-store`; any other failure is
      `:git-helper/image-build-failed`, carrying the build's reason.
   4. Returns `{:digest id}`, so `start!` and the `run` argv use the built id.
3. Messages: two new (`:oci/git-helper-image-not-in-store`,
   `:oci/git-helper-image-build-failed`); `:oci/git-helper-image-not-local` and
   `:oci/git-helper-image-unmarked` reworded for a built image.

### Known limits

1. An interrupt during the gateway-image path throws with the
   `:gateway/image-interrupted` text, which names the model gateway, for the
   helper's image too.
2. A build still running when `:prepare-timeout-ms` ends keeps going and keeps
   its id for a later launch, as the gateway's does.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `oci-cli-git-helper-test`:
   1. New `test-the-helper-runs-the-id-its-own-build-wrote`, through the real
      gateway-image path with the runtime stubbed: the build's id is returned,
      built once with the helper's tag and bound, inspected by id and reused
      while the store holds it; an identity naming another id is
      `:git-helper/image-not-local`; a store without the id is
      `:git-helper/image-not-in-store` and the next preparation builds again.
   2. New `test-a-failed-or-unfinished-helper-build-fails-the-preparation`: a
      failed build and a build still running give their codes, and the call
      names `:git-helper` with the prepare bound.
   3. The existing launch rows stub `gateway-image/ensure-image!` and
      `image/image-identity`; the launch row checks the inspect reads the id
      the build gave. The row for a cancel during `image/ensure-image!`'s
      check is removed: that path is no longer called, and
      `gateway-image-test` covers the interrupted inspect.
2. `oci-cli.gateway-image-test`: new
   `test-another-image-key-builds-and-keeps-its-own-id`: the gateway's and the
   helper's images are each built once with their own tag and kept under their
   own key, and the gateway's call reuses its id with the same argv as before.
   The existing gateway rows are unchanged and pass.
3. `git-helper-image-integration-test` (projects/miniforge): runs where the
   helper image is local. The test adds `--network=none` and
   `--pull=never` to every build `launch!` starts, so the build reuses the
   base and the layers the local image was built with and reaches no
   network. The launch keeps its built id in a cache of the test's own, so
   each run of the test builds. A row checks the one build ran with both
   flags, and another that the running helper's image is the id the build
   wrote. A build that cannot
   finish offline fails the test with a message naming the cause and the
   remedy: rebuild the helper image with network, then rerun. A host
   without the image, as in CI, makes no call past the gate and asserts
   nothing; the test prints no skip line.
4. Mutants, each restored after the run.

### Results

Run on f4891cf98e, after the merge of the git helper PR's head
d0150d38c5, Podman 5.8.3 with the Dockerfile's pinned Alpine 3.25 base
local:

1. 13 namespaces, 265 tests, 1862 assertions, 0 failures:
   `oci-cli-git-helper-test` 33, `oci-cli.gateway-image-test` 19,
   `oci-cli.gateway-sidecar-test` 28, `oci-cli.gateway-test` 16,
   `oci-cli.network-test` 10, `oci-cli-security-gate-test` 39,
   `oci-cli-test` 81, `oci-cli-image-test` 25, `images-test` 6,
   `dockerfile-pins-test` 5, `executor-image-type-test` 1,
   `git-helper-runtime-version-test` 1, `git-helper-image-integration-test` 1.
2. The integration test built the helper image from the local base, and the
   running helper's image was the id the build wrote. It passed in 30.5 s, left no helper container and added no image.
3. Eight mutants, all caught and restored:
   1. inspecting the helper's tag instead of the built id, 2 failures;
   2. accepting an inspect whose id differs from the built id, 1;
   3. not mapping an id the store does not hold, 1;
   4. not mapping a build still running to `:timeout`, 1;
   5. the helper asking for the gateway's key, 4;
   6. one kept id for every image key, 1;
   7. tagging every build as the gateway's image, 2;
   8. the not-in-store failure without its `:reason-code`, 3.
4. Warm, best of three: the new tests take 10.0 ms, 0.3 ms and 4.0 ms, so they
   stay in the component.

Copilot's review of 244eaf21ff, thread 5085643291: run on the merge of the
git helper PR's head b0413cce87, with the helper image local:

1. The same 13 namespaces, 266 tests, 1878 assertions, 0 failures. The
   integration test passed in 14.9 s with every build offline, left no
   helper container and added no image.
2. A mutant that drops `--network=none` from the build was caught, 1
   failure, and restored.

Copilot's review of 2ae7e03221, threads 5086571084 and 5086571163: run on
the merge of the git helper PR's head dfb0fd6766, with the helper image
and its base local:

1. The same 13 namespaces, with the integration test run twice in one
   JVM: 267 tests, 1903 assertions, 0 failures. Each integration run built
   the image offline, in 13.7 s and 13.6 s, left no helper container and
   added no image.
2. Three mutants, each caught and restored: no `--network=none`, 1
   failure; no `--pull=never`, 1; the test's id cache pointed at the
   process-wide one, 1 failure on the second run.

## Deployment Plan

None: nothing calls `launch!` yet.

## Related Issues/PRs

1. #3561: the git helper container this PR is stacked on.

## Checklist

1. [x] Apache header present on this doc.
2. [x] Results recorded above.
3. [x] stratum-lint passes on the changed files without warn mode.
