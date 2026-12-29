<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): the model gateway sidecar's image

## Overview

Adds `oci-cli.gateway-image`, which builds the model gateway sidecar's image (N11-delta-2 §8.3) from its bundled
Dockerfile with the runtime's `--iidfile` option and returns the id the build wrote. `task-runner-images` now leaves
the gateway image out, so `ensure-all-images!` no longer builds it by name. Based on main. Nothing calls
`ensure-image!` yet: the sidecar lifecycle that runs the image comes in the next PR.

## Motivation

The sidecar holds the provider key, so what it runs must be what the executor built. An image's name proves
nothing: a registry image, or one pulled, can carry the same name. The executor therefore runs the sidecar only
from the id its own build wrote, as §8.3 requires.

PR #3318 listed the gateway image in `task-runner-images`, so `ensure-all-images!` built it by name like a task
image. Acceptance item 42 requires the sidecar to run the id the executor's own build produced, never an image found by
name, so only the executor's build may be run. This PR therefore takes the image out of `task-runner-images`.

## Changes in Detail

1. `executor/docker/Dockerfile.task-gateway`, from #3318: its header says the executor builds the image itself,
   from this file alone, and runs only the id its build wrote, in place of the manual `podman build` line.
2. `runtime/images.edn`: the `:gateway` comment says the same, and that `task-runner-images` leaves it out.
3. `runtime/images.clj`: `task-runner-images` leaves out `:gateway` as it does `:default`, reversing #3318. No
   capsule runs the gateway image, so it is not an `:image-type` choice, and `ensure-all-images!` does not build it
   by name.
   The file also gets stratum labels, and `image`, `dockerfile` and `default-image` read the loaded map directly
   so that it stays within three layers; they return what they did before.
4. `oci-cli/gateway_image.clj`, new:
   1. `ensure-image!`: the gateway image's id for the descriptor's runtime. The first call builds it and keeps
      the id, keyed by the runtime kind, its executable and the sha256 of the Dockerfile. A later call reuses
      the id only once `present?` finds it with `image inspect`. The image can be removed (`rmi`, a prune), or
      the runtime can reach another store, such as rootless and rootful Podman or another connection, which the
      descriptor does not name. A miss drops the id and builds again. A failed build is not kept, so the next
      acquisition builds again. A build's id, from its own build or one it joined, is returned only once `present?`
      finds it in the store the runtime reaches then, since the runtime can have moved to another store during the
      build. Otherwise the acquisition fails with `:egress/gateway-image-failed`, and the next one finds the kept id
      missing and builds again.
      Each pass of its loop names its stages in order: the kept id, whether `present?` finds it, the build it
      claims, and that build's result. One flat `cond` then decides, the one level of nesting rule 002 allows.
   2. `claim!` starts or joins the build under one lock, so one build runs per key at a time, on its own thread. It
      starts one only when the key's entry is still the one the caller found missing; when another build stored an
      entry after the caller's lookup, the caller checks that entry instead. Each build stores a new map, so this
      holds when a rebuild writes the same id. The build stores its entry and leaves `builds` under the same lock,
      so neither can come between a claim's check and its start. The build's thread turns an exception the build
      throws into `:egress/gateway-image-failed`. An Error or an interrupt in the cause chain (`resource-cleanup`'s
      `fatal-cause`) propagates instead, out of the caller's deref. A call that finds one running waits on it, at
      most `wait-ms`. Past that it fails with `:egress/gateway-image-building`, and the build goes on and keeps its
      id for a later acquisition in the process. The message says so, says that the layers fetched so far stay
      cached, and says to retry the run.
   3. `build!`: copies the Dockerfile into a new directory, the build context and nothing else, and runs
      `build --iidfile <file> -t <name> -f <Dockerfile> <context>`, for at most the ceiling `ensure-image!` gives
      it, its `build-ms` argument. It reads the id from
      the iidfile and removes the directory. A throw before that removes it through `resource-cleanup`'s
      `after-failure!` and propagates, the removal's own failure suppressed on it. A removal that fails after the
      build returned keeps the build's result, success or failure, with the removal's message under `:cleanup`;
      an Error or interrupt from the removal propagates. A build an interrupt ended (exit 130, the flag set again)
      throws an `InterruptedException` with the flag still set, which `claim!` propagates, and is no build failure.
   4. `image-id`: the `sha256:<64 hex>` id in iidfile text. Podman 5.8.3 writes the prefixed form, and a bare
      id is prefixed.
   5. A build that fails, or writes no id, fails with `:egress/gateway-image-failed` before anything else of
      the launch exists.
   6. `present?`: an `image inspect` an interrupt ended throws the same way, so an interrupted acquisition keeps the
      kept id and starts no build.
5. `runtime/messages/en-US.edn`: the build failure messages, the store refusal's reason and the interrupt's message.
6. `components/dag-executor/deps.edn` adds `resource-cleanup`, which `gateway_image.clj` and the existing
   `worktree/boundary/submodules.clj` require. The workspace's `:dev` and `:test` aliases put every component on
   the classpath, which hid the missing entry. resource-cleanup depends only on slingshot, so no cycle forms.
7. `specs/normative/N11-delta-2-egress-control.md`, Annex A: the model gateway bullet says `task-runner-images`
   leaves the gateway image out, so `ensure-all-images!` does not build it, and records how `ensure-image!`
   (`oci_cli/gateway_image.clj`) builds and keeps it, with nothing but its tests calling it, and the build ceiling
   it is given.
8. The build ceiling is configuration (rule 007). The Gateway schema (`backend_schema.clj`) takes an optional
   `:build-timeout-ms`, a positive integer, beside `:drain-ms`, and `backends.edn` declares 900000 for `:claude`.
   `resolve-gateway` (`oci_cli/gateway.clj`) puts the active value in the resolved gateway: the declaration's, else
   `default-build-timeout-ms`, 15 minutes, the fallback. `ensure-image!` takes it as `build-ms` and passes it to
   `build!`, which no longer has a constant of its own. One image serves every backend, so a build already running
   keeps the ceiling it started with; §5.8.1's table lists the key and says so, and Annex A names it.

## Testing Plan

1. `gateway-image-test`:
   1. Iidfile text gives a prefixed, lowercased id, and anything else gives none.
   2. The first call builds once, with the Dockerfile alone in the context, `--iidfile`, the `:gateway` name,
      `-f` and the context. It removes the build's directory, and a second call reuses the id. Another runtime
      kind, or another executable of the same kind, builds its own.
   3. A kept id that `image inspect` no longer finds is built again. Once the store holds it again, it is
      reused.
   4. Two calls that wait 10 ms on a build still running are refused with `:egress/gateway-image-building`, and
      the second waits on the first one's build. The build goes on to its end, and a later call reuses its id
      without another build.
   5. A build that fails, writes no id or writes something that is not an id is refused, and the next call
      builds again. So is a build whose runtime command throws: the waiting caller gets
      `:egress/gateway-image-failed` with the exception's message, not an `ExecutionException`. An
      `AssertionError` from the runtime command propagates, and `builds` is left empty. It still propagates
      when removing the directory also fails, with that failure suppressed on it.
   6. A caller paused after its lookup, while another caller's build runs to its end, uses that build's id
      and starts no second build. A caller holding an entry another build has replaced with the same id gets
      `::changed` from `claim!`, which leaves the new entry and starts nothing. A build that ends while the test
      holds the claim lock stores nothing until the lock is free.
   7. A build that returns a failure, followed by a removal that throws, is refused with the build's reason and
      the removal's message under `:cleanup`.
   8. The gateway Dockerfile's `FROM` and babashka `ARG`s equal the clojure image's. It has no `COPY` or `ADD`,
      and its user is 1000:1000.
   9. Acceptance item 42, the build side: with an image already tagged with the gateway's name, the first call
      still builds and returns the build's id, and every lookup is of that id. The next PR's sidecar runs it.
   10. An `image inspect` an interrupt ends propagates the interrupt, its flag set, keeps the kept id and starts no
       build. A build an interrupt ends throws the interrupt, its flag set, and removes its directory. A build that
       ran in one store and is joined from another, after the runtime moved, is refused; the next call in the new
       store builds there and gets the id. The fake build now puts its image in the store, as a real one does. The
   test changes the store only once the first build has read it, which a promise the build delivers shows.
2. `dockerfile-pins-test` reads the gateway Dockerfile through `images/entry`, finds its download pinned and
   checked, and keeps #3318's check of one babashka version across images. `images-test`: `:gateway` is fully
   qualified and has its Dockerfile, and a test fails if it goes back into `task-runner-images`.
3. `oci-cli-image-test`, `executor-test` and `interface-test` pass unchanged, with the tests above, on the JVM.
4. By hand on Podman 5.8.3: the bundled Dockerfile, copied alone into a new context and built with `--iidfile`,
   writes `sha256:<id>`. `run --pull=never <id> bb --version` prints babashka v1.13.231, and the default user is
   uid 1000.
5. A cold build, measured on the same Podman machine in a new, empty store (`podman --root` and `--runroot` in
   a directory removed afterwards), took 19 s, including the eclipse-temurin base pull and the babashka
   download. The default acquisition timeout is 120 s. A slower network can still outlast it, and the
   `:egress/gateway-image-building` refusal covers that case.
6. Each of these mutants failed the tests: reusing a kept id without `image inspect`, starting a second build
   beside a running one, keying without the executable, letting a throwing build's exception escape, starting
   a build without checking for a newer entry, comparing entries by value, storing the entry outside the lock,
   letting a failed removal replace the build's result, and dropping the removal's message.
7. Each of the follow-up commit's two mutants failed the tests: `task-runner-images` keeping `:gateway`, and
   `ensure-image!` reusing an image found by name. The second first hung the test run for an hour:
   `test-a-caller-paused-after-its-lookup-uses-the-build-that-ended-meanwhile` waited on its pause promise without a
   bound, and under that mutant no caller reaches `claim!`. Every wait on a promise in `gateway-image-test` now
   gives up after 5 s, so a wait that gives up fails its test. The one poll left, for the build thread's `BLOCKED`
   state in the claim-lock test, is bounded at 5000 reads a millisecond apart, since no event signals a thread's
   state.
8. Each of the review fixes' mutants failed the tests: the interrupt check dropped from `present?`, or from `build!`,
   and a completed build's id returned without `present?`.
9. The build ceiling: `gateway-test` checks that `resolve-gateway` gives the declaration's `:build-timeout-ms`, and
   the fallback without one. `gateway-image-test` checks that the build's runtime command runs for at most the
   ceiling `ensure-image!` is given. `backends-schema-test` refuses 0, a negative value and a non-integer, and
   accepts 1800000. Each mutant failed the tests: the declared value ignored, the build run with a fixed ceiling,
   and the schema taking any value.

## Deployment Plan

No change for capsules: nothing calls `ensure-image!` yet, and nothing calls `ensure-all-images!`, the one
build path that read the gateway entry from `task-runner-images`.

## Related Issues/PRs

1. #3315: the N11-delta-2 §5.8 and §8.3 spec.
2. #3334, merged: the gateway's topology and sidecar gate. This PR was stacked on it.
3. #3318, merged: the gateway image's Dockerfile and `:gateway` entry. This PR takes the entry out of
   `task-runner-images`.
4. #3325, #3329 and #3330: the gateway program the image runs.
5. #3265: runs the agent CLI in the capsule. The gateway supplies its credential.
6. #3359, merged: put Annex A on main. Each gateway PR updates it for what it adds.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered
