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
      exists, in order: an executor with no gateway records (`:egress/gateway-unrecorded`), then as §5.8.9 step 1
      orders them a profile with no gateway (`:none`, `:full` and any profile outside
      `topology/profile-capabilities`), the profile's capabilities, a value that is not a backend's keyword, nil and
      false included (`:gateway/backend-unnamed`, which names the value's type and never the value), an agent
      backend (`launch/agent-backend`) other than the gateway's (`:gateway/backend-mismatch`, naming both backends),
      then `gateway/resolve-gateway`'s. A refusal before the backend checks names the backend by `backend-label`, its
      type for anything but a keyword. Each check runs only once those before it pass, so a refusal is never
      replaced by a later check's. On success, the env-config the security gate checks and what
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
      a release that throws carries it on its own throw, after a step's returned failure as after a throw.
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
   with the gateway's outcome (`cleaning-up-on-throw`). A gateway release that throws still deletes the directory
   once the capsule is gone. The directory stays while the capsule's removal has not succeeded: it is mounted into
   the capsule, and its claim keeps the name from another acquire. After the gateway's start the gate runs again,
   with the time left before the run's deadline then, and the capsule launches from that plan, so its keep-alive
   does not include the time the start took. The keep-alive counts from the capsule's own start, in whole seconds
   rounded up (`launch/keep-alive-command`). A deadline passed by then launches nothing, and the start's
   rollback releases the gateway. A launch without a gateway is gated once, as before. The record takes the
   warnings of the gate the capsule launched from. A start that fails, returned or thrown, created no capsule, so
   its rollback lists none: it releases this attempt's gateway once, a record the start left included, and deletes
   the session directory. A create that throws stays the failure, with its rollback's outcome, or what the rollback
   threw, attached. `release-environment!` releases the gateway after the capsule, whether or not the capsule's
   release succeeded. An Error in the capsule's release, which its unchanged `try` does not catch, still releases the
   gateway and is rethrown with the gateway's outcome, and a gateway release that throws carries the capsule's
   result (`attaching-on-throw`). A record built without `gateways`, as tests do, refuses a gateway launch.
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
   `suppressed-tree`, the throw and every throwable it suppresses, each once by identity in first-seen order, so two
   throwables that suppress each other end the walk. `removing-unless-ok` uses both and moves to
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
   6. The model gateway bullet says that the gate runs again after the start, that a failed acquire deletes its
      session directory even when the gateway's release throws, that a sidecar release that throws carries the
      capsule's release, that a start whose removal throws keeps its record, and that `suppressed-tree` visits each
      throwable once.
9. N11-delta-2 §5.8.9 says that a capsule whose removal fails does not keep the sidecar, and why. Its step 4 gates
   the capsule's launch again with the time left after the gateway's start.
10. N11-delta-2 §5.8.1's refusal list gains a backend that is not a keyword and an agent backend other than the
    gateway's.
11. `oci-cli/gateway-sidecar`: after a start step's returned failure, a release that throws carries that failure
    on its throw too (`attaching-on-throw`), so the acquire's `:outcomes` keep why the start failed. A staging
    throw whose directory delete also throws carries the attempt and the directory under `:release-record`
    (`carrying-record`, which the release's throw path now shares), so the start keeps that record. A gate that
    refuses or throws, whose directory delete then throws, carries the directory's record the same way, and after
    a refusal the refusal too (`attaching-on-throw`). A program directory that `dir-trust/check-made-dir`
    refuses, whose delete throws, carries the refusal on that throw too. `release!` of a record with no sidecar,
    a program directory's alone, lists no container.
12. `oci-cli/gateway`: `https-url?` also refuses an upstream URL with userinfo, an empty one included, with
    `:egress/gateway-upstream-invalid`. The `:gateway/upstream-invalid` message gains the rule and still names
    the variable, not the URL. N11-delta-2 §5.8.1 lists it.
13. `oci-cli/gateway-sidecar`: a gate refusal whose program directory delete returns a failure keeps the
    directory's record, not the start's full record. `release!` runs a directory delete that throws inside
    `attaching-on-throw` with the result of the steps before it, so the throw keeps the evidence read from the
    sidecar.
14. `oci-cli/acquisition`: `:acquire-failed` lists the class name of each cleanup's own throw under
    `:cleanup-throws`, leaving out the ex-infos that carry an outcome or a release record, and no message.
15. `oci-cli/gateway-acquire`: a rollback releases the gateway with `rollback-release!`, which tries a failed
    release once more, out of reach of an interrupt like the first, and keeps the first release's evidence entry
    when it had one. One that fails again, with a record left, puts `:gateway-left` on the acquire's failure: the
    attempt, the sidecar's name and the networks' names, and nothing else (`left`). An acquire that finishes after
    its deadline is released with `late-release!`, which logs a release that fails or throws, through the catalog
    (`:oci/late-release-failed`), with its code or class and `:gateway-left`, then returns the result or rethrows.
    The executor takes `:logger` from its config. N11-delta-2 §5.8.9 and Annex A say so.
16. `oci-cli/gateway-acquire`, for the review of 5537788cee:
    1. `with-evidence-of` keeps complete evidence (`:evidence/model-gateway`) that the retry read. The first
       release's entry replaces only an unavailable marker or none.
    2. Each release in `rollback-release!` runs in `attaching-left-on-throw`. A throw is rethrown unchanged, with
       the first release's failure, or a release failure (`:gateway/release-threw`) when there was none, attached
       with `:gateway-left`, so the `:acquire-failed` error keeps both. Nothing is attached when there was no
       failure and no record is left.
    3. `late-release!` also logs an ok release with `:released? false`, a capsule whose `rm -f` failed. The result
       is unchanged.
    4. `late-failure!` logs an acquire that failed after its deadline and carries `:gateway-left`, with its code,
       through the catalog (`:oci/late-acquire-left`). It runs no release. The executor's deadline callback calls
       it for a failed result.

    N11-delta-2 §5.8.9 and Annex A say so.
17. For the review of f41d88068e:
    1. `oci-cli/acquisition`: `attaching-on-throw` and `cleaning-up-on-throw` mark a cleanup's throw where it
       throws (`mark-cleanup-throw!`): a suppressed ex-info with its class name, on the throw and on the Error or
       interrupt in its cause chain, once per throw. `acquire-failed-result` names the marked throws under
       `:cleanup-throws`, so a cleanup's Error that `after-failure!` rethrows is named, and the failure it replaced
       is not.
    2. `late-release!` logs a release that throws through `cleanup/after-failure!`, so a log that throws is
       suppressed onto the release's throw. A failed release whose capsule was not removed either adds
       `:capsule-released? false` to its log.
    3. `:oci/late-release-failed`, `:oci/late-acquire-left`, the two docstrings, the executor's comment, §5.8.9
       and Annex A say the acquire finished after its caller stopped waiting, at its deadline or on an interrupt.
       `acquisition_interrupt_integration_test/test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon`
       covers the interrupt path.
    4. The registry `:flags` vectors for network create, attach and remove (§8.2) are a separate PR after this
       stack.
18. For the review of 174b7f452a: `oci-cli/gateway-sidecar`'s `carrying-record` marks its removal's throw as a
    cleanup's (`mark-cleanup-throw!`). A staging or gate throw whose directory delete also throws, and a start throw
    whose release throws, now name that throw under `:cleanup-throws`. A sweep of every oci_cli function that runs a
    cleanup in a catch or `finally` and rethrows found one more unmarked: `oci-cli/gateway-image`'s `build!`. A
    build that throws now removes its directory through `cleaning-up-on-throw`, which marks that removal's throw,
    and a removal after the build that throws an Error or an interrupt is marked before it propagates.
19. For the review of e322187af9:
    1. `oci-cli/gateway-acquire`'s `late-release!` logs `:capsule-released? false` when the release throws after the
       capsule's removal said `:released? false`, as it already did for a returned failure. It reads the capsule
       result attached to the throw through the new `acquisition/attached-outcomes`. That reader,
       `acquire-failed-result` and `gateway-acquire/start!`'s record read now walk the suppressed tree through one
       function, `throwables/tree-data`.
    2. `oci-cli/gateway-image`'s `build!`: when the build returned a failure and deleting its context throws an
       Error or an interrupt, the build's failure is attached to that throw before it propagates, so the acquire's
       `:outcomes` holds it. An ok build is not attached. Since the merge of main cfdd72c0c3, the git helper's image
       build runs through the same `build!` body under its own image key, so a fatal throw from its directory
       removal is marked (Change 18) and carries a failed build in the same way.
    3. `oci-cli/gateway-sidecar`'s `start!`: when a step throws and the first release fails, that release's result
       is attached to the throw as an outcome as well as kept with the release record, so the acquire's `:outcomes`
       holds it once.
20. For the review of b0f392e379:
    1. `oci-cli/gateway-acquire`'s `late-release!` docstring states what `cleanup/after-failure!` does with a log
       that throws: an Exception is suppressed onto the release's throw; an Error or an interrupt is rethrown in its
       place, with the release's throw suppressed on it and the interrupt flag set again.
    2. `oci-cli/gateway-sidecar`'s `release!`: a program directory removal that throws now carries the first failure
       of the steps before it, else `:egress/gateway-release-failed` for the directory
       (`:gateway/program-dir-remove-threw`), with the evidence either way. It no longer carries `:released? true`.
       The other `attaching-on-throw` calls in this PR attach a failure, or the result of a step that completed
       before the guarded one ran.
    3. `oci-cli/gateway-acquire`'s `prepare` checks in §5.8.9 step 1's order, after the executor's records (Change
       1 item 1). The executor-records refusal and the `:none` refusal name the backend by `backend-label`.
21. `oci-cli/gateway`'s `sidecar-run-args`: the sidecar starts with the runtime's `:default-mounts-mask`, as the task
    capsule does (#3625); for Podman, an empty read-only tmpfs at `/run/secrets`. `oci-cli/gateway-gate`'s
    `check-sidecar` requires it after the secret tmpfs. N11-delta-2 §5.8.4 item 7 and its gate's rule 3,
    N11D2.EG.47, test obligation 46 and Annex A say so.

### Known limits

1. A release that finds no record removes nothing of the gateway, as §5.8.9 requires, but does not yet look for a
   sidecar or network with an expected name and fail with `:egress/gateway-unowned` (EG.42). That check makes two
   runtime listings on every OCI release, gateway or not, and existing tests release through the factory executor,
   so they would call the real runtime CLI. It follows in its own PR, which fakes those listings, and that PR must
   be on main before #3265 merges.
2. `:restricted` is refused (`:egress/capability-missing`), as #3334 records.
3. Two acquisitions of one task share the capsule's name, and so the gateway record's key, until #3605 gives each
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
      gateway included; its cancel waits until the fake create has started, and the fake create spins at most
      10 s, so an acquire that no longer stops at its deadline fails the test instead of hanging it.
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
   9. A gateway release that throws keeps the capsule's result on the throw. One that throws in a rollback, after a
      failed create, a failed attach or a failed start, still deletes the session directory. A gateway start that
      takes 10 s of a deadline 60 s ahead gives the capsule's `run` argv a 50 s sleep; one that ends past the
      deadline gives `:timeout`, runs no capsule and releases the sidecar. The record holds the second gate's
      warnings alone, and a second gate that throws releases the sidecar. The fixture gives `prepare` an empty
      process env, never this host's, and a row checks it.
   10. A launch without the key runs the security gate once.
3. `oci_cli_test.clj`: the rollback's listing names the attempt label and the capsule's name.
4. `network_test.clj`: `connect!`'s argv and its failure. `gateway_sidecar_test.clj`: a removal that fails after a
   throw is suppressed on what propagates, the throw or the Error in its cause chain; and `gateway-acquire/start!`
   over the real `start!`, whose throw has an Error cause, keeps the record when the removal fails and when it throws
   an Error, which puts the record a level down in the suppressed tree. A delivery that fails, whose release then
   throws an Error, keeps the record too, and the throw carries the delivery's failure. A staging write that
   throws, whose delete then throws, keeps the directory's record, and that record's release lists no container
   and deletes the directory. A gate refusal whose delete throws an Error, and a gate that throws whose delete
   throws, keep the directory's record, and the refusal is in the throw's suppressed tree. A refused program
   directory whose delete throws an Error keeps the refusal and the record in that Error's suppressed tree.
   `throwables_test.clj`: the walk's first-seen order on an acyclic tree, and a two-node cycle visited once.
   `gateway_test.clj`: an upstream override with a user and password, a lone user, or an empty userinfo is
   refused, and the refusal names the variable and holds no part of the URL. `gateway_sidecar_test.clj`: a gate
   refusal whose delete fails keeps a record of the attempt and the directory alone, and a sidecar release whose
   directory delete throws an Error carries the evidence. `oci_cli_gateway_test.clj`: each rollback table row
   names its cleanup throws by class; a rollback whose sidecar release fails twice tries it twice and names what
   it left, with no token or upstream in the failure's printed form; one that fails and then succeeds leaves no
   record and keeps the first release's evidence; one whose second release finds no record, or fails with none
   left, has no `:gateway-left`; and a late release that fails is logged once with its code and
   what it left, one that throws is logged with its class and rethrown, and one that succeeds logs nothing. For the
   review of 5537788cee: a retry that reads complete evidence after a first release with none keeps it, whether the
   retry succeeds or fails; a retry that throws carries the first failure's evidence and `:gateway-left`, and a
   first release that throws with its record left carries `:gateway-left` and is not retried, both read through
   `acquire-failed-result`; an ok late release with `:released? false` is logged once with that flag; and an
   acquire whose create fails after its deadline, with both gateway releases failing, is logged once with its code
   and `:gateway-left`, with no token.
   For the review of f41d88068e: the failure table's `:cleanup-throws` column names each cleanup's own throw,
   rethrown or suppressed (an IOException create with an AssertionError delete gives the AssertionError); a late
   release that throws while its log throws gives the release's throw with the log's suppressed; and a late release
   whose gateway and capsule both fail is logged once with both.
   For the review of 174b7f452a: a staging throw and a gate throw, each with a directory delete that throws, carry
   that delete's throw marked as a cleanup's. A gateway image build Error whose directory delete throws, and a
   build that succeeds whose directory delete throws an Error, each carry that delete's throw marked as a cleanup's.
5. On this head, the 77 dag-executor and model-gateway test namespaces pass: 961 tests, 6583 assertions. The
   project tests that drive an OCI acquire against a fake runtime (`environment_deadline_integration_test`,
   `oci_output_integration_test`), `dir_trust_id_integration_test`, #3642's `acquisition_interrupt_integration_test`
   and main's `capsule_time_limit_test`, which ran on this machine's Podman with the minimal task image already in
   the store, pass: 33 tests, 167 assertions. No test that builds an image was run. No new test takes 50 ms after
   its first pass, and no first pass takes 100 ms. On 4fd7381ce1, eight mutants of the wiring were each
   caught:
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
   of the env-config; and the outcome put on the wrapper when an Error cause is rethrown. On 63daa15074, seven more,
   for the review of c1c445bf93, are each caught: an outcome or record not also put on the Error cause; a release that
   throws without the record; the record read only from the throw's own suppressed list; a rollback's capsule removal
   that throws skipping the gateway's release; the same in `release-environment!`; the credential resolved before the
   profile; and every check run before the first refusal. The mutants of the three catches now on
   `cleaning-up-on-throw` restore their earlier behavior and are each still caught. For the reviews of 9fafe2b8a9
   and 174cb1d7d8, nine more, each undoing one fix, are each caught: `tree-seq` in place of the identity walk; the
   host env passed to `prepare`; the plain `release!` after a returned start failure; the gateway release in
   `release-environment!` without the capsule's result; the directory not deleted when the gateway release throws;
   one gate only; the first gate's warnings on the record; the attempt's rollback after a refused second gate; and a
   second gate that throws without the start's rollback. For the review of dc06b68d8a, four more are each caught:
   the second gate run on every launch; the release after a returned start failure without that failure on its
   throw; the staging delete's throw without the record; and a record with no sidecar listed. For the review of
   f254879f2a, four more are each caught: the gate's throw path deleting without the record; the gate's refusal not
   on the delete's throw; the refusal path deleting without the record; and an acquire with no timeout, which the
   deadline test now fails instead of hanging. For the two findings of that review in code already on main, two
   more are each caught: an upstream URL with userinfo accepted, and a refused program directory's delete without
   the refusal on its throw. For the review of 962f08fcca, ten more are each caught: the full record kept after a
   gate refusal; no `:cleanup-throws`; the release's directory delete without the evidence on its throw; no second
   release; no `:gateway-left`; `:gateway-left nil` with no record left; the whole record as what was left; a late
   release's failure not logged; its throw not logged; and the second release's evidence kept over the first's.
   For the review of 5537788cee, five more are each caught: the first release's marker kept over the retry's
   complete evidence; a retry's throw without the first failure; a first release's throw without what is left; an
   ok late release with `:released? false` not logged; and a failed late acquire not logged.
   For the review of f41d88068e, three more are each caught: cleanup throws inferred from the tree again; the
   log run before the rethrow; and the capsule's flag dropped from the log.
   For the review of 174b7f452a, three more are each caught: `carrying-record` without the mark; the image build's
   removal Error unmarked; and the image build's directory removal back in a catch that does not mark it.
   For the review of e322187af9, six more are each caught: a late release's throw without the capsule's flag; the
   flag on every throw; a failed build not attached to the cleanup's Error; an ok build attached; the first release
   of a start that throws not attached; and that release attached twice. The three mutants of the review of
   174b7f452a are each still caught.
   For the review of b0f392e379, five more are each caught: a late release whose log's throw is swallowed; a
   directory removal that throws carrying an ok release; the raw backend in the `:none` refusal; the raw backend in
   the executor-records refusal; and `prepare`'s earlier order. `gateway_acquire_test` covers the order and a
   credential-like string backend under `:none`, `:full` and an executor with no records, checked over the printed
   result. `oci_cli_gateway_test` covers a late release whose log throws an Error or an interrupt, and
   `gateway_sidecar_test` a directory removal that throws after a full removal and after a failed network removal.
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

   It has not been rerun on this head.
7. The sidecar's mounts mask (Change 21): `gateway_test` requires Podman's run args to carry the registry's
   `/run/secrets` tmpfs and Docker's to carry none. `gateway_gate_test` refuses Podman's argv without it or with
   it writable, and Docker's with it added. A mutant that drops it from `sidecar-run-args`, and one where the gate
   ignores it, are caught. A Podman 5.8.2 container from the gateway image, started with the sidecar's mount flags,
   showed `/run/secrets` as an empty `ro` tmpfs and the secret tmpfs writable by the sidecar's user.

## Deployment Plan

No caller sets `:model-gateway/backend` until #3265's wiring, so no run changes on merge.

A launch config with more than one fault reports the first in this order: an executor with no gateway records, a
profile with no gateway, the profile's capabilities, the backend value, the agent backend, then the declaration and
the credential. A refusal names a backend by its type until the backend has been checked. For example, a nil
backend under the `:none` profile is refused with `:egress/gateway-needs-network`, where it was
`:egress/credential-not-substitutable` before this review.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: the lines past 595 fix confirmed review findings in this PR and its gateway paths.

The PR is at 2029 reportable lines. It was at 595 before Copilot's review of 4fd7381ce1, whose threads found faults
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

Changes 1, 2 and 5 do this, and Testing Plan 1, 2.4, 2.8, 4 and 5 cover it. It was at 1114 before the fixes for
Copilot's reviews of 9fafe2b8a9 and 174cb1d7d8:

1. The capsule's keep-alive came from the gate before the gateway's start, so a slow start could carry it past the
   run's deadline (5080651515).
2. A start that returned a failure, and whose release then threw, lost its record (5080651454).
3. A gateway release that threw in a rollback left the session directory (5080651489).
4. A gateway release that threw in `release-environment!` lost the capsule's result (5080651531).
5. `suppressed-tree` did not end on two throwables that suppress each other (5082123197).
6. The lifecycle tests gave `prepare` this host's process env (5082123274).

Changes 1.3, 2 and 5 fix them, and Testing Plan 2.9 and 4 cover them. It was at 1272 before the fixes for
Copilot's review of dc06b68d8a:

1. A launch without a gateway was gated twice (5082624480).
2. A release that threw after a returned start failure lost that failure (5082624526).
3. A staging throw whose directory delete threw left no record (5082624593).
4. §5.8.9 step 4 said the keep-alive ends by the deadline; it counts from the capsule's start, rounded up to whole
   seconds (5082624568).

Changes 2, 9 and 11 fix them, and Testing Plan 2.10 and 4 cover them.
It was at 1333 before the fixes for Copilot's review of f254879f2a:

1. The start's docstring and Annex A, both this PR's, said a start whose delete throws keeps its record, which the
   gate's path did not, and after a gate refusal that throw lost the refusal (5083108498).
2. The deadline test's fake create spun until the test released it, so an acquire that no longer stopped at its
   deadline hung the test (5083108564).

Change 11 fixes the first, and Testing Plan 2.4 and 4 cover them. The same review found two more in code already on
main, which this PR's gateway paths use, so they are fixed here:

1. An upstream override with userinfo is refused (5083108375).
2. A refused program directory whose delete throws keeps the refusal on that throw (5083108452).

Changes 11 and 12 do this, and Testing Plan 4 and 5 cover it.

It was at 1422 before the fixes for Copilot's review of 962f08fcca, which found four more in this PR's code
(5083957522, 5083957419, 5083957474 and 5083957346). Changes 13 to 15 fix them, and Testing Plan 4 and 5 cover
them.

It was at 1642 before the fixes for Copilot's review of 5537788cee, which found four more in this PR's code
(5084708993, 5084709041, 5084709094 and 5084709139). Change 16 fixes them, and Testing Plan 4 and 5 cover them.

It was at 1763 before the fixes for Copilot's review of f41d88068e, which found four more in this PR's code
(5085364136, 5085364249, 5085364305 and 5085364359). Change 17 fixes them, and Testing Plan 4 and 5 cover them.
A fifth (5085364209) is the §8.2 registry vectors, a separate PR.

It was at 1796 before the fix for Copilot's review of 174b7f452a, which found one more in this PR's code
(5086347728), and the sweep that followed found one more of the same kind. Change 18 fixes both, and Testing Plan 4
and 5 cover them. Most of its lines re-indent `build!`'s body under `cleaning-up-on-throw`.

It was at 1867 before the merge of main f54ef51e32, whose `remove-attempt-containers` takes a label: the gateway's
name filter became that function's fourth argument.

It was at 1880 before the fixes for Copilot's review of e322187af9, which found three more in this PR's code
(5089253774, 5089253868 and 5089253927). Change 19 fixes them, and Testing Plan 2 and 5 cover them.

It was at 1930 before the fixes for Copilot's review of b0f392e379, which found three more in this PR's code
(5090304008, 5090304125 and 5090304209). Change 20 fixes them, and Testing Plan 2 and 5 cover them.

It was at 1971 before Change 21, which gives the sidecar the runtime's mounts mask that #3625 gave the task capsule.

## Related Issues/PRs

1. #3265, which sets the key, under the condition above.
2. #3376, the drain, which this branch is stacked on, and #3348, merged: the sidecar's start and release.
3. #3331, the launch plan's gateway env, and #3334, the topology.
4. #3330, merged: the gateway program and its entry point, whose program files the sidecar mounts.
5. #3576, merged: the rollback listing's `--no-trunc`. #3605, per-attempt capsule names (known limit 3).

## Checklist

1. [x] Apache header on new Clojure sources.
2. [x] Messages through the catalog.
3. [x] Anomalies returned as data; throws only where the acquire already rethrows.
4. [x] Test descriptions in "given … → …" form.
5. [ ] CI green.
6. [ ] Copilot review addressed.
