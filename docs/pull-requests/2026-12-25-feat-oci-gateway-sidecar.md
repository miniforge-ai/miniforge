<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(dag-executor): start and release the model gateway sidecar

## Overview

Adds `oci-cli.gateway-sidecar`, which runs N11-delta-2 §5.8.9 steps 1 to 3 for one acquisition and releases what
they made: the image id, the program directory, the gate on the sidecar's argv, the gateway network, the sidecar,
the secret's delivery and the ready line. Release reads the gateway's evidence lines and removes the sidecar, the
networks and the program directory, each only when it carries the acquisition's ownership label. `oci-cli.dir-trust`
checks that no user but this one and root can change the temp root or any directory above it before the program
directory is made there, and that the entry made is a directory this user owns and alone can write.
`network/create-network!` now takes the registry option keys the topology names. Nothing calls
`start!` or `release!` yet: the next PR wires them into acquire and release.

### Size

This PR is 1409 reportable lines against main, 809 over the 600-line budget. 825 of them are tests. The
excess comes from review fixes to `start!` and `release!` and from their record:

1. Rollback on a throw or an interrupt, and release out of reach of an interrupt.
2. Evidence read only from the owned sidecar, the evidence-unavailable marker, and evidence kept on a failed
   release.
3. Annex A and this doc's record of `start!` and `release!`, and the fifth argument that main's network
   integration test now passes to `create-network!`.
4. A gate refusal whose program directory cannot be deleted, and the ready wait's clock.
5. The sidecar named by its full id, and the program directory opened last, 43 lines with their tests.
6. The state read after the ready line, 97 lines, and the program directory's check, 230 lines, each with its
   tests.
7. The image build's ceiling passed through, the delivery and the ready wait naming the sidecar by the id its
   `run` printed, and a staging refusal kept when its directory cannot be deleted, 131 lines with their tests.
8. The temp root checked against this process's uid before the program directory is made, and the directory
   made checked without following a link and refused when its group or others can write, 260 lines with their
   tests.

`start!`'s rollback is `release!`, so the two cannot land in separate PRs.

MINIFORGE_PR_BUDGET_OVERRIDE: start!'s rollback is release!, so both land in one PR; review fixes bring it to 1409

## Motivation

The sidecar holds the provider key, so the executor must start it from what was checked, and a start that fails
part way must leave nothing behind. Release must remove only what this acquisition made: a sidecar or network of the
same name from another acquisition stays.

## Changes in Detail

1. `oci-cli/gateway_sidecar.clj`, new:
   1. `start!` takes the ownership id, the capsule's name, the topology, the resolved gateway, the token, the
      program's classpath files and the longest wait for the image build. In order:
      1. `gateway-image/ensure-image!`, with the resolved gateway's `:build-timeout-ms`, the longest a build it
         starts may run.
      2. `stage-program!`.
      3. `gateway-gate/check-sidecar` on the argv `gateway/sidecar-run-args` builds. A refusal deletes the program
         directory and runs no runtime command; a deletion that fails goes under the refusal's `:cleanup` and into its
         message, with the record under `:release-record`.
      4. Then, and only then, each network with the topology's option keys and the ownership label, the sidecar's
         `run`, the delivery of `gateway/secret-bytes` on the stdin of `gateway/deliver-args`, and a wait of at
         most 30 s for the ready line on the sidecar's stdout. `run-sidecar!` takes the full container id the
         `run` printed, and the delivery and the ready wait name the sidecar by that id. A `run` whose output is
         not one full id is `:egress/gateway-start-failed`; the messages name the sidecar.

      It returns the record `release!` takes, with the networks the capsule joins after its `run`. On a failure it
      releases that record and returns the failure; a release that fails too goes under the failure's `:cleanup`
      and into its message, with the record, which holds no secret, under `:release-record`. On a throw, an
      interrupt included, it releases the record through `resource-cleanup`'s `after-failure!`; a release that
      fails is suppressed on the throw, as an `ex-info` holding the same `:cleanup` and `:release-record`, and the
      throw propagates.
   2. `stage-program!`: a new directory holding the listed classpath files under `src/` and the gateway's
      configuration as `config.edn`, mode 755 for directories and 644 for files, since the sidecar's user reads it
      and nothing in it is secret. A file missing from the classpath is `:egress/gateway-program-missing`, before
      any directory exists. A throw while the directory is filled removes it and propagates. The directory's name
      records the ownership id. The configuration is printed with fixed printer settings, as `secret-bytes` is.
      The JDK creates the directory owner-only, and each path's mode is set before its directory's, so the
      directory opens to others last, once nothing in it is writable by them. Before the directory is made,
      `dir-trust/check-root` checks java.io.tmpdir's real path and each directory above it. When a user other
      than this one and root could change one of them, the file system gives no POSIX owner and mode, or this
      process's uid cannot be read, the result is `:egress/gateway-program-dir-unsafe`, naming the directory with
      its owner uid and mode, and nothing is made. The directory is made in that real path. Before any file is
      written, `dir-trust/check-made-dir` reads it without following a link; when it is not a directory this user
      owns and alone can write, it is deleted and the result is the same refusal. A deletion that fails goes under
      the refusal's `:cleanup` and into its message, with the attempt and the directory under `:release-record`.
      `:dir` is the real path.
   3. `release!`: finds the sidecar by its name and the ownership label together, reads the evidence lines from
      its stdout and removes it, both by its full id (`ps --no-trunc`), then removes each network through
      `network/remove-network!`. A runtime resolves an exact name before a short id, so a short id that is also
      another container's name would reach that container. It
      deletes the program directory only when the directory's name records the same ownership id. Another
      acquisition's sidecar, networks and directory stay, and its evidence is not read. Every step runs even when
      one before it fails. When there is no owned sidecar, or `logs` fails, the result carries
      `:evidence/model-gateway-unavailable` with the reason (`:no-sidecar`, `:timed-out`, `:capture-limit` with
      the limit's bytes, or `:runtime-failed` with the exit code) and no `:evidence/model-gateway`, so missing
      evidence never reads as a run that made no model calls. The runner fails past its 64 MiB capture limit
      and drops the output, so evidence is whole or marked missing, never cut short. The reason holds none of
      the runtime's stderr, which can carry the sidecar's own. A network still in use fails with
      `:egress/network-in-use`, and a program directory that cannot be deleted with
      `:egress/gateway-release-failed`, returned rather than thrown. A failure carries the evidence entry in its
      data too: once the sidecar is gone, a second release can only find `:no-sidecar`. `release!` runs out of
      reach of an interrupt (`acquisition/without-interrupt`): an interrupted runtime command fails and leaves
      the flag set, and every later command would then fail too and leave the sidecar that holds the
      credential. An interrupt pending before it, or arriving during it, is set again afterwards. #3359
      specifies the evidence marker.
   4. A failed `run`, delivery or ready wait is `:egress/gateway-start-failed`, with the runtime's stderr, and so is
      a `run` that prints no full container id. The
      argv holds no secret, so neither does the stderr. The ready line counts only when an `inspect` made after
      that read reports the sidecar running; a failed `inspect` accepts nothing and the wait goes on. The ready
      wait fails at once when `inspect` reports the sidecar stopped, ready line or not; its output is not put in
      the message, which must hold no part of the credential. Each read
      of the logs or the state in the wait is bounded by the time left, and a ready line read after the deadline does
      not count. The wait reads the time and pauses through the clock it is given; `start!` gives it `system-clock`,
      the JVM's.
2. `oci-cli/dir_trust.clj`, new: `trusted?` is the rule over a directory's `unix:uid` and `unix:mode`: owned
   by uid 0 or this process's uid, and not writable by its group or others unless its sticky bit is set.
   `process-uid` is this process's effective uid as `/usr/bin/id -u` prints it, or nil. It runs `id` with an
   empty environment and stops it when it has not exited within `id-timeout-ms`, 5 seconds, or when the calling
   thread is interrupted, which leaves the thread's interrupt flag set. java.base gives no uid,
   and the namespace loads under Babashka through the `miniforge` bb task, so it uses no class outside java.base.
   `check-root` applies the rule to a root's real path and every directory above it, the file system's root
   included, and returns the real path to make a directory in. With no uid it returns `:no-uid`, and on a file
   system without the `unix` attributes `:unchecked`. `check-made-dir` reads the entry made in that path in one
   call, without following a link or resolving its path, and passes only a directory that this uid owns and that
   `trusted?` passes. Callers turn the outcome into their own refusal.
3. `oci-cli/network.clj`: `create-network!` takes the registry flag keys of its options, as
   `gateway-topology/topology` gives them. That is `[:isolated-network-create :gateway-route-metric]` for the
   gateway network. Main's `network_in_use_integration_test.clj` (#3316) passes `[:isolated-network-create]`, the
   options the four-argument form used.
4. `runtime/messages/en-US.edn`: the start and release messages, the `run` that printed no full id, the temp
   root's three refusals and the program directory's.
5. `specs/normative/N11-delta-2-egress-control.md`: §5.8.4 item 5 states the temp root's and the program
   directory's checks, with
   conformance row N11D2.EG.51 and Test Obligation 52, and §5.8.9 step 3 the state read after the ready line,
   with Test Obligation 51, and that the delivery and the start's reads name the sidecar by the full id its
   `run` printed, with Test Obligation 53. Annex A: the model gateway bullet names `start!` and `release!`,
   which call `ensure-image!`, `create-network!` and `remove-network!` and have no caller but tests, says
   `gateway_sidecar.clj` requires `gateway_gate.clj`, says release reads the sidecar's output while it runs, and
   says no sidecar runs the gateway program outside tests.
   The naming and release bullet no longer says that `create-network!` and `remove-network!` have no caller and
   that no code creates a sidecar.

## Testing Plan

1. `gateway-sidecar-test`, against a fake runtime CLI that keeps what it creates with its labels:
   1. The program directory holds the files and the configuration, with the modes above, and the configuration
      reads back whole under a caller's `*print-length*` and `*print-level*` of 1. A missing file is refused,
      naming it. The directory stays owner-only until every path in it has its mode, and its own is set last.
      Under a temp root writable by all without the sticky bit, on a file system with no owner and mode to
      check, and with no process uid to read, staging is refused with `:egress/gateway-program-dir-unsafe` and
      nothing is made in the root. Through a temp root that is a link, the directory is made in the root's real
      path. When the made entry is a link to a directory of this user, staging is refused, the link is removed,
      and nothing in its target is written or has its mode changed. When the refused directory's deletion
      throws, the refusal is returned, with the failed deletion under `:cleanup` and in its message and the
      directory under `:release-record`.
   2. `start!` creates the network with the route metric and the label, then runs exactly the argv
      `sidecar-run-args` gives, delivers the secret on stdin once, and reads the ready line. No argv holds the
      token or the value. `release!` returns the evidence lines and leaves no sidecar, network or directory. The
      fake runtime prints a new full id for each `run`, and the delivery, the logs and the state read name it.
      With another container that takes the sidecar's name once its `run` returns, the secret reaches only the
      container the `run` started. `run-sidecar!` returns a full id followed by a newline, and refuses a short
      id, a name, a line before the id, no output, and a failed `run`, whose stderr it keeps.
   3. A failed network create, `run` or delivery, and a gateway that never reports ready, each leave no sidecar
      and no network. A sidecar that stops fails after one state check. A sidecar that prints the ready line and
      then stops fails the start and leaves no sidecar, network or directory. With a state read that fails, a
      ready line is not accepted and the wait runs out. A start whose every state read fails ends at the
      deadline, with no state read after it, and leaves no sidecar, network or directory.
   4. An interrupt while `start!` waits for ready, and a step that throws, leave no sidecar, network or
      directory, and the throw propagates, the interrupt flag with it. A `run` an interrupt ended (exit 130, the
      flag left set, as the real helpers do) is still removed, since the fake ends every command while the flag
      is set, and the flag is set again afterwards. A removal that fails after a failed start is reported under
      `:cleanup` and in the message, with the record under `:release-record` and no secret in the failure. A throw
      while the program directory is filled removes it.
   5. A refused image, or a token the gate finds in the argv, runs no runtime command. The image build is given
      the resolved gateway's `:build-timeout-ms`. A gate refusal whose program
      directory cannot be deleted returns the refusal, not a throw, with the failed removal under `:cleanup` and in
      its message and the record under `:release-record`, and still runs no runtime command.
   6. A record with another ownership id, or with one that starts this one's, removes nothing, keeps the
      directory and reads no logs. A network that cannot be removed fails release, and the sidecar and the
      directory still go. With another container named the sidecar's short id, release removes the sidecar and
      leaves the other.
   7. A `logs` that fails during release with exit 1, the timeout's exit code or the capture limit's gives the
      matching reason under `:evidence/model-gateway-unavailable`, still removes the sidecar, the network and
      the directory, and copies none of the runtime's stderr. A record with no owned sidecar gives
      `:no-sidecar`. Readable logs give the lines as before. When a network removal then fails too, the failure
      holds the same reason, and a release whose network removal fails after readable logs holds the lines.
   8. On a clock the test advances, a ready wait of 20 ms whose read of the logs takes 30 ms fails as not ready,
      though the read returned the ready line, and gives that one read a bound of 20 ms.
   9. A release with an interrupt pending before it, and one interrupted while it reads the logs, both return
      the evidence lines and remove everything, with the flag set again afterwards. A program directory whose
      deletion throws is a release failure, not a throw, and after a failed start the start's own failure is
      kept with it under `:cleanup`. A delivery that throws, followed by a network that cannot be removed,
      propagates with the failed release suppressed on it, holding the cleanup code and the record and no
      secret.
2. `dir-trust-test`: rows for another user's directory, root's and ours, group- and all-writable ones, with and
   without the sticky bit, and a process running as root. `process-uid` is the owner of a directory this process
   made, and nil with no program at `id-program`'s path and on an interrupted thread, with the flag set
   afterwards. This host's java.io.tmpdir passes `check-root`, with its
   real path and this process's uid, and a directory made there passes `check-made-dir`. A root writable by all
   fails, naming it, and passes once its sticky bit is set. A root checked against another uid fails; with no uid
   it is `:no-uid`, and on a file system without the `unix` attributes `:unchecked`, with no uid read. A root
   reached through a link gives its target's real path. A made entry passes only as a directory this uid owns
   and its group and others cannot write: another uid's, root's, one its group or others can write, one with the
   sticky bit that its group or all can write, a link and a file fail. In a root
   that passed, only this uid and root can change an entry, so another directory of this uid at the same name
   passes.
3. `dir-trust-id-integration-test`, in projects/miniforge since it starts processes: a stand-in `id` sees no
   `HOME`, so `id` runs with an empty environment, and one that has not exited within the bound gives no uid.
4. `network-test`: the options follow the keys, in order. 44 tests, 343 assertions with `gateway-sidecar-test`,
   `dir-trust-test` and `dir-trust-id-integration-test`, on the JVM. Six passes of `gateway-sidecar-test` in one
   JVM put two rows near the 100 ms that moves a test to projects/miniforge. Their best of passes 2 to 6 is under
   it: `test-a-failed-start-removes-what-it-made` 72.9 ms, and
   `test-unreadable-evidence-is-marked-missing-and-release-still-removes-everything` 70.1 ms. Their first passes
   took 104.6 ms and 95.8 ms. These mutants each failed the tests: no
   rollback on a throw, `release!` within
   reach of an interrupt, a failed release after a throw dropped, a directory failure thrown or dropped, a failed
   release without the evidence,
   the rollback's failure dropped, no stop check, no removal on a throw while staging, evidence read by name or
   without the owner, the directory deleted without the owner or matched by prefix, the configuration printed
   with the caller's bindings, an unbounded log read, a late ready line accepted, no release record, an empty
   evidence list for unreadable logs or for no sidecar, the runtime's stderr copied into the reason, a gate refusal's
   deletion unguarded, its failed removal dropped or a release in its place, a release dropping a directory failure,
   the ready wait on the JVM's clock, `ps` without `--no-trunc`, the program directory's modes set from the
   root down, a ready line accepted without the state read after it, one accepted on a failed state read, the
   program directory filled without its check, a refused directory left on disk, a check that ignores the
   sticky bit, the owner or group write, a file system without POSIX attributes treated as trusted, a fixed
   build ceiling in place of the resolved one, the secret
   delivered to the sidecar's name, the ready wait reading by name, the steps given the name, a `run` whose output
   is not checked, a staging refusal's delete through the old path, and its failed delete dropped. For the temp
   root: the uid taken from the root's owner, no uid read as a pass, the id program run without its check, run
   with this process's environment or with the interrupt flag dropped, the
   root check skipped, and the directory made in the root's path as given. For the made entry: a link followed,
   the owner not compared, the mode not checked, the sticky bit exempting it, a non-directory passed, and the
   check skipped.
5. By hand on Podman 5.8.3, with the program files of #3330 and the declaration of #3311, a fake key, and the
   upstream set by the §5.2 override to a local TLS stub. The stub ran in a container on the gateway network,
   from the gateway image's JDK, with a test certificate the sidecar's bb was told to trust. For this run only,
   the script added a truststore to the program directory and three `-D` options to bb's command.
   1. `start!` took 0.9 s with the image cached. The sidecar ran as 1000:1000, read-only, with
      `no-new-privileges`, on the gateway network only, with 9 env entries, all from its image.
   2. `HEAD /api/hello` got 204 with no `Content-Length`. A `POST /v1/messages` with no auth got 403
      `credential-not-issued`. One with the token, sent with `Upgrade: h2c`, got 403 `upgrade-refused`. One with
      the token over HTTP/1.1 got the stub's 200.
   3. The stub received exactly one request. Its `x-api-key` was the fake key. No `authorization` or `upgrade`
      header arrived, and the token appeared in no header and not in the body.
   4. `release!` returned four evidence lines and removed the sidecar, the network and the program directory.
      The stub was removed before it.

## Deployment Plan

No runtime change: nothing calls `start!` or `release!` yet.

Known limit: a sidecar log past the runner's 64 MiB capture limit is recorded as unavailable (`:capture-limit`),
not cut short. The runner stops the `logs` call there and drops its output.

Known limit: on a host whose temp directory has no POSIX attribute view, the gateway does not start. Staging its
program fails with `:egress/gateway-program-dir-unsafe`, since the directory's owner and mode cannot be checked
(N11-delta-2 §5.8.11 item 11).

Known limit, closed by #3376: release reads the gateway's lines while the gateway still runs. The gateway writes a
request's line when its relay finishes, so a request in flight at that read loses its line, and release still
returns the list as whole. #3376, stacked on this PR, stops the sidecar first and keeps the lines only when the
gateway's drained line and its count show every line was read (#3359's §5.8.9 and §5.8.10). It merges right after
this PR, and S2b-3, the first caller of `start!` and `release!`, stacks on it, so no caller reaches main without
it.

## Related Issues/PRs

1. #3315: the N11-delta-2 §5.8 spec.
2. #3359, merged: the spec of the evidence marker, and Annex A on main. Each gateway PR updates Annex A for what it
   adds.
3. #3342, merged: the gateway image. This PR was stacked on it.
4. #3334, #3331: the topology, the gate and the launch plan this PR runs.
5. #3325, #3329 and #3330: the gateway program the sidecar runs.
6. #3265: runs the agent CLI in the capsule. The gateway supplies its credential.
7. #3376: the drain fix, stacked on this PR. It merges right after this PR.

## Checklist

- [x] Apache header on every Clojure source
- [x] No more than three layers per namespace
- [x] Messages through the catalog
- [ ] Every Copilot finding fixed or answered
