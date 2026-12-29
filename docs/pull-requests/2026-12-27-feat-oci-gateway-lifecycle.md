<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): an OCI acquisition starts and releases its model gateway

## Overview

An OCI acquisition whose env-config has the key `:model-gateway/backend` now runs N11-delta-2 §5.8.9's lifecycle. It
refuses what the gateway cannot serve before anything exists, starts the gateway sidecar before the capsule,
creates the capsule with the gateway's URL and a run token in place of the credential, and attaches the capsule to
the gateway network. Release removes the capsule, then the sidecar and its network, and returns the gateway's
evidence. A launch without the key is unchanged. No caller sets the key yet; #3265 does. Annex A says what an
acquisition now does.

## Motivation

PR #3265 runs a governed run's agent CLI inside its capsule, where no provider credential reaches it. The operator
chose a run-scoped gateway token: the provider key stays outside the capsule, in a per-capsule sidecar, and the
capsule holds only a token. The earlier PRs built the gateway program (#3325, #3329, #3330), the network (#3316),
the launch plan's gateway env (#3331), the topology (#3334), the image (#3318, #3342), and the sidecar's start,
release and drain (#3348, #3376). Nothing in the acquire path called them. This PR does.

### Condition on #3265

1. The wiring in #3265 must set the key for every governed run whose agent CLI runs in the capsule, and must refuse
   to launch an agent CLI in a capsule whose acquire record has no gateway. Fail closed. Never fall back to a raw key
   or to no credential.
2. The EG.42 PR (known limit 1) must be on main before #3265 merges.
3. The release handle PR and the live qualification PR (EG.45), each its own PR, must be on main before the first PR
   that lets a production path set the key.

## Changes in Detail

1. `oci-cli/gateway-acquire`, new:
   1. `prepare`: for a launch with the key `:model-gateway/backend`, whatever its value, the refusals before anything
      exists, in order: a value that is not a backend's keyword, nil and false included (`:gateway/backend-unnamed`,
      which names the value's type and never the value), an agent backend (`launch/agent-backend`) other than the
      gateway's (`:gateway/backend-mismatch`, naming both backends), an executor with no gateway records
      (`:egress/gateway-unrecorded`), the profile's capabilities, its topology (`:none` and `:full` refused), then
      `gateway/resolve-gateway`'s, as §5.8.9 step 1 orders them. Each check runs only once those before it pass, so
      a refusal is never replaced by a later check's. On success, the env-config the security gate checks and what
      `start!` takes,
      with a new token (§5.8.3 item 1). The env-config names the agent backend `prepare` checked under
      `:agent-backend`, so the gate and the launch plan use that backend. Without the key, the env-config unchanged.
   2. `gateway-env-config`: the keys `launch/build-launch-plan` reads (#3331): the credential names, the capsule's
      gateway URL and token, the sidecar's name for `NO_PROXY`, the runtime's own `NO_PROXY`, and the provider
      variables. Its `:env` loses every credential name the backend reads, so the env-config that the gate,
      `create-container` and the record see holds no credential value.
   3. `start!`: starts the sidecar (`gateway-sidecar/start!`) and records it under the capsule's name before the
      capsule exists, so a release by environment id, the abandoned acquire's included, finds it. A start whose own
      removal failed, returned or thrown, leaves a record, which is kept under the capsule's name unless another
      record holds it, so the rollback and a later release can retry it. A thrown start's record is read from
      anywhere in the throw's suppressed tree (`throwables/suppressed-tree`). `gateway-sidecar/start!` suppresses
      it on the throw and on the Error or interrupt in its cause chain (`throwables/suppress-where-rethrown!`), and
      a release that throws carries it on its own throw, which `after-failure!` rethrows or suppresses.
   4. `attach!`: joins the capsule, by the id its create returned, to each network this launch's record names
      (`:capsule-attach`) after `create`. It never reads another acquisition's record of the same name.
   5. `release!`: releases the recorded gateway after its capsule and forgets the record once released, so a failed
      release can be retried. A failed acquire passes its attempt, and a record of another attempt stays: a second
      acquire of the same name must not release the first acquisition's gateway.
   6. `merged-release`: the release result. Both released: the capsule's data with the gateway's evidence. A failed
      capsule release stays the result, with the gateway's outcome under `[:error :data :model-gateway]`. An
      acquire's failure keeps its rollback's gateway release the same way. A failed sidecar release keeps the
      capsule's data, its `:released?` included, under `:capsule`.
   7. `image-wait-ms`: the gateway image build's bound, the acquisition's timeout.
2. `oci-cli`: the executor record gains `gateways`, an atom the factory creates. `acquire-environment!` calls
   `prepare` first, before the task image build, so a refusal costs no build, and gates its env-config. It starts the
   gateway after the session directory is claimed and attaches the capsule before bootstrap. The session mount waits
   until `prepare` and the image build pass, so a refusal makes no session root. Each failure path after the sidecar
   starts shares one rollback: it removes the capsule, releases the gateway, then deletes the session directory once
   the capsule is gone, so a delete that throws never keeps the gateway, and it returns the gateway's outcome for the
   failure to keep. A capsule removal that throws still releases the gateway, keeps the directory and is rethrown
   with the gateway's outcome (`cleaning-up-on-throw`). A start that fails, returned or thrown, created no capsule,
   so its rollback lists none: it releases this attempt's gateway once, a record the start left included, and deletes
   the session directory. A create that throws stays the failure, with its rollback's outcome, or what the rollback
   threw, attached. `release-environment!` releases the gateway after the capsule, whether or not the capsule's
   release succeeded. An Error in the capsule's release, which its unchanged `try` does not catch, still releases the
   gateway and is rethrown with the gateway's outcome. A record built without `gateways`, as tests do, refuses a
   gateway launch.
3. `oci-cli/network`: `connect!`, `network connect`, failing with `:egress/network-attach-failed`.
4. `oci-cli/container`: `remove-attempt-containers` takes the capsule's name and lists by it as well as by the
   attempt label, so a failed create's rollback leaves the sidecar, which carries the same label, to its own release.
5. `oci-cli/acquisition`: `removing-unless-ok` takes `merge-removal`, which joins the cleanup's result to the failure
   it follows. A throw keeps what it would replace: `attach-outcome!` adds a result as a suppressed ex-info to the
   throw and to the Error or interrupt in its cause chain (`suppress-where-rethrown!`), `attaching-on-throw` adds the
   failure or outcome in hand when a cleanup throws, and `cleaning-up-on-throw` runs `f` and, when it throws, a
   cleanup after the throw through `resource-cleanup`'s `after-failure!`, which suppresses the cleanup's own throw
   onto the failure, rethrows an Error or an interrupt in preference and forms no suppression cycle. The cleanup's
   result goes on what is rethrown. `acquire-failed-result` returns each attached result under `:outcomes`, from
   `suppressed-tree`, the throw and every throwable it suppresses. `removing-unless-ok` uses both and moves to
   stratum 2. `suppress-where-rethrown!` and `suppressed-tree` live in a new namespace, `oci-cli/throwables`, so
   `acquisition` keeps to three layers.
6. `oci-cli/launch`: `agent-backend`, the agent backend `build-launch-plan` keeps credentials for, is shared with
   `prepare`.
7. Messages `:network/attach-failed`, `:gateway/unrecorded`, `:gateway/backend-unnamed` and
   `:gateway/backend-mismatch`. `dag-executor` depends
   on `model-gateway` for the program files the sidecar mounts.
   Each project that includes `dag-executor` (data-foundry, miniforge-core,
   miniforge-tui) gains the component too. Without it, `poly check` fails with error 107 for those projects, and their
   jars would lack the files the executor copies into the sidecar. With this first JVM caller, `poly check` no longer
   prints warning 207 for model-gateway in the miniforge project.
8. N11-delta-2 Annex A:
   1. The model gateway bullet opens with what an acquisition with the key does, in place of "No acquisition creates
      a gateway". It names the new callers: `gateway_acquire.clj` requires `gateway_topology.clj` and
      `gateway_sidecar.clj`, calls `start!`, `release!` and `connect!`, and reads the `:claude` backend's `:gateway`
      map. Its sentence on `components/model-gateway` now says that each project with `dag-executor` lists it and
      `gateway_acquire.clj` requires it, in place of "no brick requires it".
   2. The agent credentials bullet says that only `gateway-env-config` sets the launch plan's `:model-gateway/*`
      keys, in place of "No code sets those keys yet".
   3. The registry bullet says that `prepare` calls `check-capabilities` for a gateway launch. `check-isolated` is
      still called only by tests.
   4. The naming and release bullet says that release removes the capsule, then its recorded gateway, and that only
      an acquisition with the key creates a network or a sidecar. It says that a failed create removes the containers
      of the capsule's name with its attempt label.
   5. The model gateway bullet says that the key's presence decides, that `prepare` runs before the session mount,
      that the capsule joins its own launch's networks by its id, that a failed acquire keeps a failed sidecar
      release, and that a failed start's record is kept, a thrown one's from anywhere in the throw's suppressed
      tree. It says that a failed start lists no capsule, that a failed
      sidecar release keeps the capsule's release, that a throw keeps the outcomes it would replace under
      `:outcomes`, and which refusals name only a type or the two backends. It says that the sidecar is removed
      after the capsule whether the capsule's removal succeeds, fails or throws.
9. N11-delta-2 §5.8.9 says that a capsule whose removal fails does not keep the sidecar, and why.
10. N11-delta-2 §5.8.1's refusal list gains a backend that is not a keyword and an agent backend other than the
    gateway's.

### Known limits

1. A release that finds no record removes nothing of the gateway, as §5.8.9 requires, but does not yet look for a
   sidecar or network with an expected name and fail with `:egress/gateway-unowned` (EG.42). That check makes two
   runtime listings on every OCI release, gateway or not, and existing tests release through the factory executor,
   so they would call the real runtime CLI. It follows in its own PR, which fakes those listings, and that PR must
   be on main before #3265 merges.
2. `:restricted` is refused (`:egress/capability-missing`), as #3334 records.
3. The sidecar runs `ai.miniforge.model-gateway.main`, which #3330 adds along with its entry in `program-files`.
   Until #3330 is on main, a sidecar started from this branch has no entry point to run, so `start!` fails
   (`:egress/gateway-start-failed`) before any capsule exists. No caller sets the key until #3265, which needs #3330
   on main first.
4. The rollback's capsule listing gains `--no-trunc` from #3576, which is on main, when main is merged up the stack
   into this branch.
5. Two acquisitions of one task share the capsule's name, and so the gateway record's key, until #3605 gives each
   launch attempt its own capsule name.

## Testing Plan

1. `gateway_acquire_test.clj`, one function at a time: `prepare`'s refusals in order, nil and false first, and the
   env-config it gives the gate, checked against the real launch plan; a new token for each acquisition; the record
   `start!` keeps, and the record a failed start leaves, returned or thrown, kept unless another holds the name; the
   networks `attach!` joins from this launch's record; which record `release!` releases and forgets;
   `merged-release`'s cases, a capsule the runtime did not remove included; a mismatched agent backend, given or
   configured, refused by name; a credential-like string as the backend refused by its type, never copied; the
   env-config naming the agent backend `prepare` checked, which the launch plan then uses; a `:none` launch with no
   credential refused for its profile; a mismatch whose credential would throw if resolved refused, never resolved.
2. `oci_cli_gateway_test.clj`, the executor's acquire and release, with the gate and the launch plan real and each
   runtime step faked. `gateway_fixtures.clj` holds what both files share:
   1. The order: task image, sidecar, capsule, attach, then at release the capsule, then the sidecar, with the
      evidence on the release result.
   2. Refusals create nothing. `:none` and an executor without records are refused before the task image build. A
      provider variable in the launch env is the gate's refusal, after the build.
   3. A sidecar that does not start creates no capsule. A create that fails or throws, or an attach that fails,
      releases the sidecar after the capsule. A failed acquire leaves another acquisition's gateway of the same name.
   4. A capsule not removed still releases its gateway, and so does a capsule release that throws an Error, which
      is rethrown with the gateway's outcome. An acquire abandoned at its deadline that finishes ok is released, the
      gateway included; its cancel waits until the fake create has started.
   5. The fake value reaches no plan, no `create-container` argument, no record, no result, no gateway record and
      nothing printed. The resolved value is a closure, which prints as an object.
   6. A rollback keeps a failed sidecar release under the acquire's failure, from a failed create and from a failed
      attach. A session directory delete that throws still leaves the gateway released. A launch without the key
      joins no network from a record left under its name. A refusal or a failed image build makes no session root.
   7. A start that fails, returned or thrown, lists no capsule, releases its gateway once and deletes the session
      directory, with the release's outcome on the failure.
   8. A throw keeps the failure it replaced and the gateway's release under `:outcomes`: a returned failure, from a
      create or an attach, whose directory delete then throws; a create that throws, whose rollback then throws; an
      attach that throws; a rollback that fails with an Error, which is rethrown with the create's exception
      suppressed; a create whose exception has an Error as its cause, which is rethrown with the outcome on it; a
      create that throws, then a delete whose throw has an Error as its cause; and an Error from the capsule listing
      after a create that throws, or from the capsule removal after an attach that fails, with the gateway released.
3. `oci_cli_test.clj`: the rollback's listing names the attempt label and the capsule's name.
4. `network_test.clj`: `connect!`'s argv and its failure. `gateway_sidecar_test.clj`: a removal that fails after a
   throw is suppressed on what propagates, the throw or the Error in its cause chain; and `gateway-acquire/start!`
   over the real `start!`, whose throw has an Error cause, keeps the record when the removal fails and when it throws
   an Error, which puts the record a level down in the suppressed tree.
5. On this head, the 27 dag-executor namespaces this branch touches or relies on pass: 392 tests, 2285 assertions. The
   project tests that drive an OCI acquire against a fake runtime (`environment_deadline_integration_test`,
   `oci_output_integration_test`) pass: 27 tests, 86 assertions. Tests that call a real runtime were not run, since they
   could build images. The slowest new test takes 25 ms. On 4fd7381ce1, eight mutants of the wiring were each caught:
   the gateway release dropped from `release-attempt!`, from the `removing-unless-ok` cleanup and from
   `release-environment!`; the attach skipped; the image build and the gate run after a refusal; a failed start ignored;
   the env-config not replaced, which leaves the credential in the capsule env; and a factory without `gateways`. On
   612de45e1e, twelve more, for the review fixes, are each caught: the name filter dropped; the directory deleted before
   the gateway's release; the gateway's outcome dropped from either rollback; an attach from any record of the name, or
   by name; the key's value tested in place of its presence; the refusal of a value that names no backend dropped; the
   session mount made before the build; a failed start's record dropped, returned or thrown; and a left record replacing
   another. On c1c445bf93, ten more, for the review of 612de45e1e, are each caught: the agent backend refusal dropped; a
   returned start failure listing capsules; a thrown start failure not releasing the gateway; the outcomes not read; the
   create catch losing its own exception; `removing-unless-ok` not attaching its cleanup's result; the capsule's data
   dropped from a failed sidecar release; the refused value printed in the message; the checked agent backend left out
   of the env-config; and the outcome put on the wrapper when an Error cause is rethrown. On this head, seven more,
   for the review of c1c445bf93, are each caught: an outcome or record not also put on the Error cause; a release that
   throws without the record; the record read only from the throw's own suppressed list; a rollback's capsule removal
   that throws skipping the gateway's release; the same in `release-environment!`; the credential resolved before the
   profile; and every check run before the first refusal. The mutants of the three catches now on
   `cleaning-up-on-throw` restore their earlier behavior and are each still caught.
6. A probe against this machine's rootful Podman 5.8.3 ran on an earlier version of this work, which carried #3330's
   gateway program and predates the task image build in the acquire. It used a local stub upstream and a visibly fake
   key, and removed everything it created:
   1. `:none` is refused and leaves nothing.
   2. Acquire took 2.7 s. The capsule is on `<c>-net` and Podman's default network; its env has no
      `ANTHROPIC_API_KEY`, `ANTHROPIC_BASE_URL=http://<c>-gateway:8790` and a 43-character token.
   3. A request through the gateway got `200`, and the stub saw the fake key in `x-api-key` and no bearer. A wrong
      token got `403` with `credential-not-issued`.
   4. Release took 6.7 s and returned two evidence lines. The value is in no result, and no record or resource is
      left.

   It has not been rerun on this head, which lacks #3330's entry point (known limit 3), and the gateway and task
   images are not built on this machine now.

## Deployment Plan

No caller sets `:model-gateway/backend` until #3265's wiring, so no run changes on merge.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: the lines past 595 fix confirmed review findings in this PR's own change.

The PR is at 1113 reportable lines. It was at 595 before Copilot's review of 4fd7381ce1, whose threads found faults
in this PR's own acquire and release:

1. The rollback removed the sidecar by its label (5068349562).
2. A directory delete that threw skipped the gateway's release, and a failed release was dropped (5068349586).
3. `attach!` read any record of the capsule's name (5068349602).
4. An explicit nil or false backend took the path with no gateway (5068349659).
5. The session root was made before a refusal (5068349689).
6. A failed start's record was dropped (5068349702).

Changes 1, 2, 4, 5 and 6 fix them, and Testing Plan 1, 2.6, 3 and 5 cover them. It was at 757 before Copilot's
review of 612de45e1e, which found more in the same code:

1. A gateway of another backend than the agent's was not refused (5071582507).
2. A failed start listed capsules, and a thrown one left its record unretried (5071582532).
3. A throw during a rollback lost the gateway's outcome and the failure it replaced (5071582571, 5071582616).
4. A failed sidecar release dropped the capsule's data (5071582660).
5. A refusal copied the rejected value (5071582738).

Changes 1, 2, 5 and 6 fix them, and Testing Plan 1, 2.7, 2.8 and 5 cover them. All change code this PR adds, so
they stay in it. It was at 959 before the fixes for Copilot's review of c1c445bf93:

1. A start's record and a cleanup's outcome go on the Error cause rethrown in a throw's place, and a release that
   throws carries the record (5073204786, 5073204895).
2. A capsule removal that throws an Error still releases the gateway, in a rollback and in `release-environment!`
   (5073204693, 5073204744).
3. `prepare` stops at its first refusal, in §5.8.9 step 1's order (5073204937).
4. The deadline test's cancel waits until the body reaches create (5073204994).

Changes 1, 2 and 5 do this, and Testing Plan 1, 2.4, 2.8, 4 and 5 cover it.

## Related Issues/PRs

1. #3265, which sets the key, under the condition above.
2. #3376, the drain, which this branch is stacked on, and #3348, the sidecar's start and release.
3. #3331, the launch plan's gateway env, and #3334, the topology.
4. #3330, the gateway program and its entry point, whose program files the sidecar mounts (known limit 3).
5. #3576, the rollback listing's `--no-trunc` (known limit 4), and #3605, per-attempt capsule names (known limit 5).

## Checklist

1. [x] Apache header on new Clojure sources.
2. [x] Messages through the catalog.
3. [x] Anomalies returned as data; throws only where the acquire already rethrows.
4. [x] Test descriptions in "given … → …" form.
5. [ ] CI green.
6. [ ] Copilot review addressed.
